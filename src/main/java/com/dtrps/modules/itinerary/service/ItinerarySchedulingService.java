package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.PlanPlace;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.Leg;
import com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.Matrix;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.entity.PlacePrice;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.*;

@Service
public class ItinerarySchedulingService {
    private static final int START = 8 * 60;
    private static final int END = 20 * 60;
    private static final int LATE_END = 23 * 60;
    static final int REST = 15;
    private static final int EXACT_LIMIT = 10;
    private static final int[][] MEALS = {{480, 570}, {660, 810}, {1050, 1140}};
    private static final String MARK = "[Cảnh báo lịch trình] ";
    static final String CROSS = "Lịch có chặng dài giữa khu vực ";
    private static final Leg ZERO = new Leg(0, 0, false);

    private final PlaceOpeningHourRepository openingHours;
    private final PlacePriceRepository prices;
    private final TravelDistanceMatrixService distanceMatrix;

    public ItinerarySchedulingService(PlaceOpeningHourRepository openingHours,
                                      PlacePriceRepository prices,
                                      TravelDistanceMatrixService distanceMatrix) {
        this.openingHours = openingHours;
        this.prices = prices;
        this.distanceMatrix = distanceMatrix;
    }

    public record Visit(Place place, LocalTime start, LocalTime end, Integer travelMinutes,
                        BigDecimal estimatedCost, String note, Long travelDistanceMeters) {
        public boolean hasTimeSlot() {
            return start != null && end != null;
        }

        Visit(Place place, LocalTime start, LocalTime end, int minutes, BigDecimal cost, String note) {
            this(place, start, end, minutes, cost, note, null);
        }

        Visit(Place place, LocalTime start, LocalTime end, int minutes, BigDecimal cost) {
            this(place, start, end, minutes, cost, null, null);
        }
    }

    public record Schedule(List<List<Visit>> days, List<String> warnings) {}
    private record Window(int from, int to) {}
    private record Stop(Place place, int duration, boolean meal, boolean late, Window[] windows,
                        int available, int slack, BigDecimal cost, boolean unknownHours) {}
    private record Day(List<Stop> stops, int[] starts, double score) {}
    private static final Day EMPTY = new Day(List.of(), new int[0], 0);

    public Schedule arrange(TravelPlan plan, List<PlanPlace> selected) {
        return arrange(plan, selected, null, null);
    }

    public Schedule arrange(TravelPlan plan, List<PlanPlace> selected,
                            Double originLatitude, Double originLongitude) {
        if (plan == null || plan.getStartDate() == null || plan.getEndDate() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Thiếu ngày bắt đầu hoặc kết thúc.");
        }
        long count = ChronoUnit.DAYS.between(plan.getStartDate(), plan.getEndDate()) + 1;
        if (count < 1 || count > 60) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Chuyến đi cần từ 1 đến 60 ngày.");
        }

        // Repository đã sắp theo mức ưu tiên. Giữ thứ tự này khi hai phương án ngang nhau.
        Map<Long, Place> unique = new LinkedHashMap<>();
        if (selected != null) {
            for (PlanPlace row : selected) {
                Place p = row == null ? null : row.getPlace();
                if (p != null && p.getPlaceId() != null) unique.putIfAbsent(p.getPlaceId(), p);
            }
        }
        if (unique.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Hãy chọn ít nhất một địa điểm.");
        }

        List<Stop> stops = new ArrayList<>();
        for (Place p : unique.values()) stops.add(prepare(plan, p, (int) count));

        Place origin = origin(originLatitude, originLongitude);
        List<Place> points = new ArrayList<>(unique.values());
        if (origin != null) points.add(origin);

        Matrix matrix = distanceMatrix.build(plan, points);

        Planner planner = new Planner(matrix, origin, preferredDailyCount(plan));

        List<Integer> dates = new ArrayList<>();
        for (int d = 0; d < count; d++) dates.add(d);

        List<Stop> possible = stops.stream().filter(s -> s.available() > 0).toList();

        List<Day> days = possible.size() <= EXACT_LIMIT
                ? planner.exact(possible, dates) : planner.improve(possible, dates);

        return result(plan, stops, days, matrix, origin);
    }

    private Stop prepare(TravelPlan plan, Place p, int days) {
        var hours = openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(p.getPlaceId());

        PlaceCategory category = p.getCategory();
        String code = code(category);

        String group = code(category != null && category.getParent() != null
                ? category.getParent() : category);

        boolean late = code.equals("nightmarket") || code.equals("barpub");

        boolean cafe = code.contains("cafe") || code.contains("coffee");

        boolean meal = !late && !cafe && (group.contains("fnb") || group.contains("food")
                || group.contains("restaurant") || code.equals("localeatery"));

        int duration = cafe ? 45 : meal || code.equals("barpub") ? 75
                : group.contains("shopping") || late ? 90 : group.contains("lodging") ? 60 : 120;

        Window[] windows = new Window[days];

        int available = 0, slack = 0;

        for (int d = 0; d < days && "ACTIVE".equals(p.getStatus()); d++) {
            Window w = window(hours, plan.getStartDate().plusDays(d), late);

            if (w != null && w.to() - w.from() >= duration) {
                windows[d] = w;
                available++;
                slack += w.to() - w.from() - duration;
            }
        }

        return new Stop(p, duration, meal, late, windows, available, slack,
                referenceCost(p.getPlaceId(), plan), hours.isEmpty());
    }

    private static String code(PlaceCategory category) {
        return category == null ? "" : Objects.toString(category.getCode(), "").toLowerCase(Locale.ROOT);
    }

    private static Window window(List<PlaceOpeningHour> hours, LocalDate date, boolean late) {
        int from = START;
        int to = late ? LATE_END : END;

        if (hours.isEmpty()) return new Window(late ? 17 * 60 : from, to);

        for (PlaceOpeningHour h : hours) {
            if (h.getDayOfWeek() == null || h.getDayOfWeek() != date.getDayOfWeek().getValue()) continue;

            if (Boolean.TRUE.equals(h.getIsClosed())) return null;

            LocalTime open = h.getOpenTime(), close = h.getCloseTime();

            if (open != null) from = Math.max(from, (open.toSecondOfDay() + 59) / 60);

            if (close != null && (open == null || !close.isBefore(open))) {
                to = Math.min(to, close.toSecondOfDay() / 60);
            }

            return from < to ? new Window(from, to) : null;
        }

        return null;
    }

    private static Place origin(Double lat, Double lng) {
        if (lat == null || lng == null || !Double.isFinite(lat) || !Double.isFinite(lng)
                || Math.abs(lat) > 90 || Math.abs(lng) > 180) return null;

        Place p = new Place();

        p.setPlaceId(Long.MIN_VALUE);
        p.setName("Điểm xuất phát");
        p.setLatitude(lat);
        p.setLongitude(lng);

        return p;
    }

    private static final class Planner {
        private final Matrix matrix;
        private final Place origin;
        private final int pace;

        Planner(Matrix matrix, Place origin, int pace) {
            this.matrix = matrix;
            this.origin = origin;
            this.pace = pace;
        }

        private Leg leg(int date, Stop previous, Stop stop) {
            if (previous != null) return matrix.leg(previous.place(), stop.place());

            return date == 0 && origin != null ? matrix.leg(origin, stop.place()) : ZERO;
        }

        // Tính giờ muộn nhất từ cuối ngày. Chỉ chờ đến giờ ăn nếu những điểm sau vẫn kịp.
        private Day evaluate(List<Stop> route, int date) {
            int n = route.size();

            if (n == 0) return EMPTY;

            int[] starts = new int[n];

            int limit = LATE_END;

            for (int i = n - 1; i >= 0; i--) {
                Stop p = route.get(i);

                Window w = p.windows()[date];

                if (w == null) return null;

                starts[i] = Math.min(w.to(), limit) - p.duration();

                if (starts[i] < w.from()) return null;

                if (i > 0) {
                    int travel = leg(date, route.get(i - 1), p).planningMinutes();

                    if (travel > LATE_END) return null;

                    limit = starts[i] - REST - travel;
                }
            }

            int cursor = START, usedMeals = 0, total = 0;

            double score = 0;

            Stop previous = null;

            for (int i = 0; i < n; i++) {
                Stop p = route.get(i);

                Leg leg = leg(date, previous, p);

                int travel = leg.planningMinutes();

                if (travel > LATE_END) return null;

                int arrival = cursor + travel;

                int start = Math.max(arrival, p.windows()[date].from());

                if (start > starts[i]) return null;

                if (p.late() && starts[i] >= 17 * 60) start = Math.max(start, 17 * 60);

                if (p.meal()) {
                    int meal = mealSlot(start, starts[i], usedMeals);

                    if (meal >= 0) {
                        start = Math.max(start, MEALS[meal][0]);

                        usedMeals |= 1 << meal;
                    } else {
                        score += 90;
                    }
                }

                starts[i] = start;

                cursor = start + p.duration() + REST;

                if (i == 0 && date == 0 && origin != null) {
                    // Chặng xuất phát đã ràng buộc giờ đến. Ưu tiên điểm đầu gần hơn mà
                    // không làm ngày đầu bị bỏ trống chỉ để tránh tính chặng xuất phát.

                    score -= (LATE_END - START - travel) * 0.05;

                } else if (i > 0) {
                    total += travel;

                    score += legCost(leg) + (start - arrival) * 0.05;
                }

                previous = p;
            }

            int excess = Math.max(0, n - pace);

            score += 8.0 * n * n + 18.0 * excess * excess;

            score += 2.0 * Math.max(0, total - DAILY_TRAVEL_WARNING);

            return new Day(List.copyOf(route), starts, score);
        }

        private static double legCost(Leg leg) {
            int time = leg.planningMinutes();

            double distance = Math.max(0, leg.meters()) / 1000.0;

            return time + distance + 4.0 * Math.max(0, time - FAR_MINUTES)
                    + (time > FAR_MINUTES ? 120 : 0);
        }

        // Một bit biểu diễn một điểm. Mỗi ngày nhận một tập con rời các ngày trước.
        // Chọn số điểm có giờ lớn nhất trước, sau đó mới so chi phí.

        List<Day> exact(List<Stop> stops, List<Integer> dates) {
            int size = 1 << stops.size(), full = size - 1;

            double[] cost = new double[size];

            Arrays.fill(cost, Double.POSITIVE_INFINITY);

            cost[0] = 0;

            int[][] chosen = new int[dates.size()][size];

            Map<Integer, Day[]> weekly = new HashMap<>();

            List<Day[]> options = new ArrayList<>();

            for (int d = 0; d < dates.size(); d++) {
                int date = dates.get(d);

                int dayKey = date == 0 && origin != null ? -1 : date % 7;

                Day[] routes = weekly.computeIfAbsent(
                        dayKey,
                        key -> routes(stops, date)
                );

                options.add(routes);

                double[] next = cost.clone();

                for (int used = 0; used < size; used++) {
                    if (!Double.isFinite(cost[used])) continue;

                    int left = full ^ used;

                    for (int set = left; set != 0; set = (set - 1) & left) {
                        Day route = routes[set];

                        if (route == null) continue;

                        int combined = used | set;

                        double value = cost[used] + route.score();

                        if (value < next[combined]) {
                            next[combined] = value;

                            chosen[d][combined] = set;
                        }
                    }
                }

                cost = next;
            }

            int best = 0;

            for (int mask = 1; mask < size; mask++) {
                if (!Double.isFinite(cost[mask])) continue;

                int diff = Integer.bitCount(mask) - Integer.bitCount(best);

                if (diff > 0 || diff == 0 && cost[mask] < cost[best]) best = mask;
            }

            List<Day> result = new ArrayList<>(
                    Collections.nCopies(dates.size(), EMPTY)
            );

            for (int d = dates.size() - 1; d >= 0; d--) {
                int set = chosen[d][best];

                result.set(d, options.get(d)[set]);

                best ^= set;
            }

            return result;
        }

        private Day[] routes(List<Stop> stops, int date) {
            int n = stops.size(), size = 1 << n;

            Day[] routes = new Day[size];

            routes[0] = EMPTY;

            int[] earliest = new int[n * size];

            double[] cheapest = new double[n * size];

            Arrays.fill(earliest, Integer.MAX_VALUE);

            Arrays.fill(cheapest, Double.POSITIVE_INFINITY);

            extend(
                    stops,
                    date,
                    0,
                    START,
                    0,
                    new ArrayList<>(),
                    routes,
                    earliest,
                    cheapest
            );

            return routes;
        }

        // Với cùng tập điểm và điểm cuối, luôn giữ đường kết thúc sớm nhất để không mất
        // khả năng ghép điểm tiếp theo. Xét thêm đường ít di chuyển dù kết thúc muộn hơn.

        private void extend(
                List<Stop> stops,
                int date,
                int mask,
                int ready,
                double travelCost,
                List<Stop> path,
                Day[] routes,
                int[] earliest,
                double[] cheapest
        ) {

            for (int i = 0; i < stops.size(); i++) {
                int bit = 1 << i;

                if ((mask & bit) != 0) continue;

                Stop p = stops.get(i);

                Window w = p.windows()[date];

                if (w == null) continue;

                Leg leg = leg(
                        date,
                        path.isEmpty() ? null : path.getLast(),
                        p
                );

                int time = leg.planningMinutes();

                if (time > LATE_END) continue;

                int end = Math.max(ready + time, w.from()) + p.duration();

                if (end > w.to()) continue;

                int set = mask | bit;

                int key = set * stops.size() + i;

                double cost = travelCost + legCost(leg);

                if (end >= earliest[key] && cost >= cheapest[key]) continue;

                earliest[key] = Math.min(earliest[key], end);

                cheapest[key] = Math.min(cheapest[key], cost);

                path.add(p);

                Day route = evaluate(path, date);

                if (route != null && (routes[set] == null || route.score() < routes[set].score())) {
                    routes[set] = route;
                }

                extend(
                        stops,
                        date,
                        set,
                        end + REST,
                        cost,
                        path,
                        routes,
                        earliest,
                        cheapest
                );

                path.removeLast();
            }
        }

        // Lịch lớn: thử hai thứ tự, sau đó cải thiện từng cặp ngày với ngân sách hữu hạn.

        List<Day> improve(List<Stop> stops, List<Integer> dates) {

            Map<Long, Integer> areas = areaOf(
                    stops.stream().map(Stop::place).toList(),
                    matrix
            );

            Comparator<Stop> byArea = Comparator.comparingInt(
                    s -> areas.get(s.place().getPlaceId())
            );

            Comparator<Stop> tight = Comparator
                    .comparingInt(Stop::available)
                    .thenComparingInt(Stop::slack);

            List<Stop> order = new ArrayList<>(stops);

            order.sort(tight.thenComparing(byArea));

            List<Day> days = greedy(order, dates.size());

            order.sort(byArea.thenComparing(tight));

            List<Day> grouped = greedy(order, dates.size());

            if (better(grouped, days)) days = grouped;

            int exactPairs = 12;

            for (int round = 0; round < 2; round++) {

                boolean changed = false;

                for (Stop p : remaining(order, days)) {
                    changed |= insert(days, p);
                }

                List<Integer> focus = new ArrayList<>(dates);

                List<Day> current = days;

                focus.sort(
                        Comparator.<Integer>comparingDouble(
                                d -> current.get(d).score()
                        ).reversed()
                );

                int pairs = 0;

                for (int a = 0; a < focus.size() && pairs < 80; a++) {

                    int i = focus.get(a);

                    if (days.get(i).stops().isEmpty()) continue;

                    for (int b = a + 1; b < focus.size() && pairs < 80; b++) {

                        int j = focus.get(b);

                        Day left = days.get(i), right = days.get(j);

                        List<Stop> pool = new ArrayList<>(left.stops());

                        pool.addAll(right.stops());

                        pairs++;

                        boolean canSolve = pool.size() <= EXACT_LIMIT && exactPairs > 0;

                        if (canSolve) {

                            for (Stop p : remaining(order, days)) {

                                if (pool.size() == EXACT_LIMIT) break;

                                if (p.windows()[i] != null || p.windows()[j] != null) {
                                    pool.add(p);
                                }
                            }

                            exactPairs--;

                            List<Day> pair = exact(pool, List.of(i, j));

                            if (better(pair, List.of(left, right))) {

                                days.set(i, pair.get(0));

                                days.set(j, pair.get(1));

                                changed = true;
                            }

                        } else {

                            changed |= exchange(days, i, j)
                                    || exchange(days, j, i);
                        }
                    }
                }

                if (!changed) break;
            }

            for (Stop p : remaining(order, days)) {
                insert(days, p);
            }

            return days;
        }

        private List<Day> greedy(List<Stop> order, int count) {

            List<Day> days = new ArrayList<>(
                    Collections.nCopies(count, EMPTY)
            );

            for (Stop p : order) {
                insert(days, p);
            }

            return days;
        }

        private boolean insert(List<Day> days, Stop p) {

            int target = -1;

            Day best = null;

            double delta = Double.POSITIVE_INFINITY;

            for (int d = 0; d < days.size(); d++) {

                if (p.windows()[d] == null) continue;

                Day original = days.get(d);

                List<Stop> route = new ArrayList<>(original.stops());

                for (int pos = 0; pos <= route.size(); pos++) {

                    route.add(pos, p);

                    Day trial = evaluate(route, d);

                    route.remove(pos);

                    if (trial != null && trial.score() - original.score() < delta) {

                        delta = trial.score() - original.score();

                        target = d;

                        best = trial;
                    }
                }
            }

            if (target < 0) return false;

            days.set(target, best);

            return true;
        }

        private boolean exchange(List<Day> days, int i, int j) {

            Day left = days.get(i), right = days.get(j);

            double limit = left.score() + right.score() - 0.001;

            for (int a = 0; a < left.stops().size(); a++) {

                Stop p = left.stops().get(a);

                if (p.windows()[j] == null) continue;

                List<Stop> x = new ArrayList<>(left.stops());

                x.remove(a);

                Day shorter = evaluate(x, i);

                for (int b = 0; b <= right.stops().size(); b++) {

                    List<Stop> y = new ArrayList<>(right.stops());

                    y.add(b, p);

                    Day longer = evaluate(y, j);

                    if (shorter != null
                            && longer != null
                            && shorter.score() + longer.score() < limit) {

                        days.set(i, shorter);

                        days.set(j, longer);

                        return true;
                    }

                    if (b == right.stops().size()) continue;

                    Stop q = y.remove(b + 1);

                    if (q.windows()[i] == null) continue;

                    x.add(a, q);

                    Day first = evaluate(x, i), second = evaluate(y, j);

                    x.remove(a);

                    if (first != null
                            && second != null
                            && first.score() + second.score() < limit) {

                        days.set(i, first);

                        days.set(j, second);

                        return true;
                    }
                }
            }

            return false;
        }

        private static boolean better(List<Day> a, List<Day> b) {

            int countA = a.stream()
                    .mapToInt(d -> d.stops().size())
                    .sum();

            int countB = b.stream()
                    .mapToInt(d -> d.stops().size())
                    .sum();

            return countA != countB
                    ? countA > countB
                    : a.stream().mapToDouble(Day::score).sum() + 0.001
                    < b.stream().mapToDouble(Day::score).sum();
        }
    }

    private static List<Stop> remaining(List<Stop> stops, List<Day> days) {

        Set<Long> used = new HashSet<>();

        for (Day day : days) {

            for (Stop p : day.stops()) {
                used.add(p.place().getPlaceId());
            }
        }

        return stops.stream()
                .filter(p -> !used.contains(p.place().getPlaceId()))
                .toList();
    }

    private static int mealSlot(int earliest, int latest, int used) {

        for (int i = 0; i < MEALS.length; i++) {

            if ((used & (1 << i)) == 0
                    && Math.max(earliest, MEALS[i][0])
                    <= Math.min(latest, MEALS[i][1])) {

                return i;
            }
        }

        return -1;
    }

    // Dùng chung cho lịch tự động và sửa tay.
    // Ưu tiên nhóm có thời gian hai chiều nhỏ nhất.
    // Không nối dây chuyền qua một điểm trung gian giữa hai đầu xa nhau.

    static Map<Long, Integer> areaOf(List<Place> points, Matrix matrix) {

        Map<Long, Place> distinct = new TreeMap<>();

        for (Place p : points) {
            distinct.put(p.getPlaceId(), p);
        }

        List<List<Place>> groups = new ArrayList<>();

        Map<Long, Integer> ids = new HashMap<>();

        for (Place p : distinct.values()) {

            int best = groups.size();

            int nearest = FAR_MINUTES + 1;

            for (int i = 0; i < groups.size(); i++) {

                int farthest = 0;

                for (Place q : groups.get(i)) {

                    Integer ab = matrix.leg(p, q).minutes();

                    Integer ba = matrix.leg(q, p).minutes();

                    if (ab == null || ba == null) {

                        farthest = Integer.MAX_VALUE;

                        break;
                    }

                    farthest = Math.max(
                            farthest,
                            Math.max(ab, ba)
                    );

                    if (farthest >= nearest) break;
                }

                if (farthest < nearest) {

                    best = i;

                    nearest = farthest;
                }
            }

            if (best == groups.size()) {
                groups.add(new ArrayList<>());
            }

            groups.get(best).add(p);

            ids.put(p.getPlaceId(), best);
        }

        return ids;
    }

    record TimedPoint(Place place, Integer minutes) {}

    private record Pair(int low, int high) {}

    private record Crossing(int index, Place from, Place to) {}

    static Map<Integer, Map<Integer, String>> repeatedAreas(
            Map<Integer, List<TimedPoint>> trip,
            Matrix matrix
    ) {

        if (trip.size() < 2) return Map.of();

        var points = trip.values()
                .stream()
                .flatMap(List::stream)
                .map(TimedPoint::place)
                .toList();

        var areas = areaOf(points, matrix);

        Map<Pair, Map<Integer, Crossing>> pairs =
                new LinkedHashMap<>();

        for (var day : trip.entrySet()) {

            List<TimedPoint> route = day.getValue();

            for (int i = 1; i < route.size(); i++) {

                Place from = route.get(i - 1).place();

                Place to = route.get(i).place();

                Integer minutes = route.get(i).minutes();

                if (minutes == null || minutes <= FAR_MINUTES) continue;

                int a = areas.get(from.getPlaceId());

                int b = areas.get(to.getPlaceId());

                if (a == b) continue;

                Pair pair = new Pair(
                        Math.min(a, b),
                        Math.max(a, b)
                );

                pairs.computeIfAbsent(
                                pair,
                                ignored -> new TreeMap<>()
                        )
                        .putIfAbsent(
                                day.getKey(),
                                new Crossing(i, from, to)
                        );
            }
        }

        Map<Integer, Map<Integer, String>> result =
                new HashMap<>();

        for (var crossings : pairs.values()) {

            if (crossings.size() < 2) continue;

            Crossing first = crossings.values()
                    .iterator()
                    .next();

            String numbers = String.join(
                    ", ",
                    crossings.keySet()
                            .stream()
                            .map(String::valueOf)
                            .toList()
            );

            String text = CROSS
                    + first.from().getName()
                    + " và khu vực "
                    + first.to().getName()
                    + " vào các ngày "
                    + numbers
                    + ". Hãy kiểm tra giờ mở cửa và cân nhắc gom các điểm cùng khu vào một ngày.";

            crossings.forEach((date, c) ->
                    result.computeIfAbsent(
                                    date,
                                    ignored -> new HashMap<>()
                            )
                            .put(c.index(), text)
            );
        }

        return result;
    }

    private Schedule result(
            TravelPlan plan,
            List<Stop> stops,
            List<Day> days,
            Matrix matrix,
            Place origin
    ) {

        List<List<Visit>> visits = new ArrayList<>();

        Map<Integer, List<TimedPoint>> trip =
                new LinkedHashMap<>();

        Set<String> warnings = new LinkedHashSet<>();

        if (origin == null) {

            warnings.add(
                    "Chưa xác định được vị trí xuất phát. "
                            + "Lịch trình được sắp xếp dựa trên các địa điểm đã chọn."
            );
        }

        for (int d = 0; d < days.size(); d++) {

            Day day = days.get(d);

            List<Visit> rows = new ArrayList<>();

            List<TimedPoint> route = new ArrayList<>();

            int usedMeals = 0;

            Place previous = null;

            for (int i = 0; i < day.stops().size(); i++) {

                Stop p = day.stops().get(i);

                int start = day.starts()[i];

                List<String> notes = new ArrayList<>();

                // DTO hiện tính các chặng giữa các điểm.
                // Giờ đến điểm đầu đã tính hành trình từ gốc.

                Leg leg = previous == null
                        ? ZERO
                        : matrix.leg(previous, p.place());

                if (d == 0 && i == 0 && origin != null) {

                    Leg first = matrix.leg(origin, p.place());

                    if (first.minutes() == null) {

                        notes.add(
                                "Chưa rõ thời gian từ điểm xuất phát. "
                                        + "Đã dành 30 phút dự phòng."
                        );

                    } else if (first.estimated()
                            || first.minutes() > FAR_MINUTES) {

                        notes.add(
                                "Từ điểm xuất phát đến đây dự kiến "
                                        + first.minutes()
                                        + " phút."
                        );
                    }
                }

                if (leg.minutes() == null) {

                    notes.add(
                            "Thiếu tọa độ để tính thời gian di chuyển. Lịch tạm dành "
                                    + UNKNOWN_LEG_BUFFER_MINUTES
                                    + " phút dự phòng cho chặng này."
                    );

                } else if (leg.minutes() > FAR_MINUTES) {

                    notes.add(
                            "Chặng di chuyển dài, khoảng "
                                    + leg.minutes()
                                    + " phút."
                    );
                }

                if (leg.estimated()) {
                    notes.add("Thời gian di chuyển chỉ là ước lượng.");
                }

                if (p.unknownHours()) {
                    notes.add(
                            "Chưa có dữ liệu giờ mở cửa. Hãy kiểm tra trước khi đi."
                    );
                }

                if (p.meal()) {

                    int slot = mealSlot(start, start, usedMeals);

                    if (slot < 0) {

                        notes.add(
                                "Khung giờ ăn chưa phù hợp hoặc đã có một bữa ăn trong khung này."
                        );

                    } else {

                        usedMeals |= 1 << slot;
                    }
                }

                String note = notes.isEmpty()
                        ? null
                        : MARK + String.join(" ", notes);

                rows.add(
                        new Visit(
                                p.place(),
                                time(start),
                                time(start + p.duration()),
                                leg.minutes(),
                                p.cost(),
                                note,
                                leg.distanceMeters()
                        )
                );

                route.add(
                        new TimedPoint(
                                p.place(),
                                leg.minutes()
                        )
                );

                previous = p.place();
            }

            visits.add(rows);

            trip.put(d + 1, route);
        }

        var areas = repeatedAreas(trip, matrix);

        // Giữ lại những địa điểm chưa thể xếp giờ.

        for (Stop p : remaining(stops, days)) {

            int d = nearestDay(p, visits, matrix);

            String reason = !"ACTIVE".equals(p.place().getStatus())
                    ? "Địa điểm chưa hoạt động."
                    : p.available() == 0
                    ? "Không có ngày mở cửa đủ lâu trong khung giờ của lịch trình."
                    : "Chưa tìm được khoảng trống phù hợp với giờ mở cửa và thời gian di chuyển.";

            visits.get(d).add(
                    new Visit(
                            p.place(),
                            null,
                            null,
                            null,
                            p.cost(),
                            MARK
                                    + reason
                                    + " Điểm này chưa có khung giờ. "
                                    + "Hãy đổi giờ, đổi điểm hoặc thêm ngày.",
                            null
                    )
            );
        }

        // Tổng hợp cảnh báo theo từng ngày.

        for (int d = 0; d < days.size(); d++) {

            List<Visit> rows = visits.get(d);

            String label = "Ngày " + (d + 1);

            for (String msg : dayWarnings(rows, plan)) {
                warnings.add(label + ": " + msg);
            }

            for (int i = 0; i < rows.size(); i++) {

                Visit v = rows.get(i);

                String area = areas
                        .getOrDefault(d + 1, Map.of())
                        .get(i);

                if (v.note() != null) {

                    warnings.add(
                            label
                                    + " - "
                                    + v.place().getName()
                                    + ": "
                                    + v.note()
                    );
                }

                if (area == null) continue;

                // Gửi riêng cảnh báo chung để màn hình tổng quan
                // có thể loại thông báo trùng.

                warnings.add(area);

                String note = v.note() == null
                        ? MARK + area
                        : v.note() + " " + area;

                rows.set(
                        i,
                        new Visit(
                                v.place(),
                                v.start(),
                                v.end(),
                                v.travelMinutes(),
                                v.estimatedCost(),
                                note,
                                v.travelDistanceMeters()
                        )
                );
            }
        }

        // Kiểm tra ngân sách của toàn chuyến.

        BigDecimal total = stops.stream()
                .map(Stop::cost)
                .filter(Objects::nonNull)
                .reduce(
                        BigDecimal.ZERO,
                        BigDecimal::add
                );

        if (plan.getBudget() != null
                && total.compareTo(plan.getBudget()) > 0) {

            warnings.add(
                    "Lịch trình vượt ngân sách dự kiến "
                            + total.subtract(plan.getBudget()).toPlainString()
                            + " "
                            + Objects.toString(plan.getCurrency(), "VND")
                            + ". Bạn vẫn có thể sử dụng hoặc điều chỉnh lịch trình."
            );
        }

        return new Schedule(
                visits,
                List.copyOf(warnings)
        );
    }

    private static int nearestDay(
            Stop p,
            List<List<Visit>> days,
            Matrix matrix
    ) {

        int best = 0;

        double minimum = Double.POSITIVE_INFINITY;

        for (int d = 0; d < days.size(); d++) {

            if (p.available() > 0 && p.windows()[d] == null) continue;

            int distance = 0;

            for (Visit v : days.get(d)) {

                if (v.hasTimeSlot()) {

                    distance = Math.max(
                            distance,
                            matrix.separation(
                                    p.place(),
                                    v.place()
                            )
                    );
                }
            }

            double score = distance + 5.0 * days.get(d).size();

            if (score < minimum) {

                minimum = score;

                best = d;
            }
        }

        return best;
    }

    private static LocalTime time(int minutes) {

        return LocalTime.of(
                minutes / 60,
                minutes % 60
        );
    }

    public List<String> dayWarnings(
            List<Visit> visits,
            TravelPlan plan
    ) {

        if (visits.isEmpty()) {
            return List.of(
                    "Ngày này chưa có địa điểm tham quan."
            );
        }

        List<String> warnings = new ArrayList<>();

        long travel = 0;

        int pending = 0;

        boolean incomplete = false;

        for (Visit v : visits) {

            if (!v.hasTimeSlot()) {
                pending++;
            } else if (v.travelMinutes() == null) {
                incomplete = true;
            } else {
                travel += v.travelMinutes();
            }
        }

        if (travel > DAILY_TRAVEL_WARNING) {

            String label = incomplete
                    ? "Thời gian di chuyển dự kiến ít nhất "
                    : "Tổng thời gian di chuyển dự kiến ";

            warnings.add(
                    label
                            + travel
                            + " phút. Nên chuyển bớt các địa điểm xa sang ngày khác."
            );
        }

        int recommended = preferredDailyCount(plan);

        if (visits.size() > recommended) {

            warnings.add(
                    "Đã chọn "
                            + visits.size()
                            + " hoạt động, nhiều hơn nhịp độ đã chọn ("
                            + recommended
                            + " hoạt động/ngày)."
            );
        }

        if (pending > 0) {

            warnings.add(
                    pending
                            + " địa điểm chưa có khung giờ phù hợp. "
                            + "Vui lòng điều chỉnh."
            );
        }

        return warnings;
    }

    static int preferredDailyCount(TravelPlan plan) {

        return switch (
                Objects.toString(
                        plan.getTravelPace(),
                        "BALANCED"
                )
                ) {

            case "RELAXED" -> 3;

            case "PACKED" -> 6;

            default -> 4;
        };
    }

    private BigDecimal referenceCost(
            Long id,
            TravelPlan plan
    ) {

        String currency = Objects.toString(
                plan.getCurrency(),
                "VND"
        );

        PlacePrice price = prices
                .findByPlacePlaceIdOrderByPriceIdAsc(id)
                .stream()
                .filter(p ->
                        p.getAmount() != null
                                && currency.equals(p.getCurrency())
                )
                .min(
                        Comparator.comparing(
                                PlacePrice::getAmount
                        )
                )
                .orElse(null);

        if (price == null) return null;

        String type = Objects.toString(
                price.getPriceType(),
                ""
        ).toUpperCase(Locale.ROOT);

        int size = plan.getGroupSize() == null
                ? 1
                : plan.getGroupSize();

        return type.contains("TICKET")
                || type.contains("MEAL")
                || type.contains("PERSON")
                ? price.getAmount().multiply(
                BigDecimal.valueOf(size)
        )
                : price.getAmount();
    }
}