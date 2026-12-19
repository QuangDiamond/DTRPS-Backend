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

import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.DAILY_TRAVEL_WARNING;
import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.FAR_MINUTES;
import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.UNKNOWN_LEG_BUFFER_MINUTES;

@Service
public class ItinerarySchedulingService {

    private static final int DAY_START = 8 * 60;
    private static final int DAY_END = 20 * 60;
    private static final int REST_MINUTES = 15;
    private static final int LOCAL_MINUTES = 30;
    private static final String WARNING = "[Cảnh báo lịch trình] ";
    private static final int[][] MEALS = {{480, 570}, {660, 810}, {1050, 1140}};

    private final PlaceOpeningHourRepository openingHours;
    private final PlacePriceRepository prices;
    private final TravelDistanceMatrixService distanceMatrix;

    public ItinerarySchedulingService(
            PlaceOpeningHourRepository openingHours,
            PlacePriceRepository prices,
            TravelDistanceMatrixService distanceMatrix
    ) {
        this.openingHours = openingHours;
        this.prices = prices;
        this.distanceMatrix = distanceMatrix;
    }

    public record Visit(
            Place place,
            LocalTime start,
            LocalTime end,
            Integer travelMinutes,
            BigDecimal estimatedCost,
            String note,
            Long travelDistanceMeters
    ) {
        public boolean hasTimeSlot() {
            return start != null && end != null;
        }

        Visit(
                Place p,
                LocalTime start,
                LocalTime end,
                int minutes,
                BigDecimal cost,
                String note
        ) {
            this(p, start, end, minutes, cost, note, null);
        }

        Visit(
                Place p,
                LocalTime start,
                LocalTime end,
                int minutes,
                BigDecimal cost
        ) {
            this(p, start, end, minutes, cost, null, null);
        }
    }

    public record Schedule(
            List<List<Visit>> days,
            List<String> warnings
    ) {}

    private record Window(
            int from,
            int to
    ) {}

    private record Day(
            List<Place> places,
            List<Visit> visits,
            double score
    ) {}

    private record Attempt(
            List<Day> days,
            List<Place> pending
    ) {}

    private record Split(
            Day first,
            Day second,
            double score
    ) {}

    private record AreaPair(
            int low,
            int high
    ) {}

    private record Context(
            TravelPlan plan,
            Place origin,
            Matrix matrix,
            Map<Long, Window[]> windows,
            Map<Long, BigDecimal> costs,
            Map<Long, Integer> areas
    ) {}

    // =====================================================
    // HÀM CHÍNH XẾP LỊCH TRÌNH
    // =====================================================

    public Schedule arrange(
            TravelPlan plan,
            List<PlanPlace> selected
    ) {
        return arrange(plan, selected, null, null);
    }

    public Schedule arrange(
            TravelPlan plan,
            List<PlanPlace> selected,
            Double originLatitude,
            Double originLongitude
    ) {

        // BƯỚC 1. Kiểm tra dữ liệu đầu vào

        if (plan == null
                || plan.getStartDate() == null
                || plan.getEndDate() == null) {

            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Thiếu ngày bắt đầu hoặc kết thúc."
            );
        }

        long count = ChronoUnit.DAYS.between(
                plan.getStartDate(),
                plan.getEndDate()
        ) + 1;

        if (count < 1 || count > 60) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Chuyến đi cần từ 1 đến 60 ngày."
            );
        }

        int days = (int) count;

        List<Place> places = selected == null
                ? List.of()
                : selected.stream()
                .filter(Objects::nonNull)
                .map(PlanPlace::getPlace)
                .filter(Objects::nonNull)
                .toList();

        if (places.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Hãy chọn ít nhất một địa điểm."
            );
        }

        List<String> warnings = new ArrayList<>();

        // BƯỚC 2. Xác định vị trí xuất phát

        Place origin = createOrigin(
                originLatitude,
                originLongitude
        );

        List<Place> points = new ArrayList<>(places);

        if (origin != null) {
            points.add(0, origin);
        } else {
            warnings.add(
                    "Chưa xác định được vị trí xuất phát. "
                            + "Lịch trình được sắp xếp dựa trên các địa điểm đã chọn."
            );
        }

        // BƯỚC 3. Tính trước khung giờ và chi phí

        Map<Long, Window[]> windows = new HashMap<>();
        Map<Long, BigDecimal> costs = new HashMap<>();
        Map<Long, Integer> availability = new HashMap<>();

        for (Place p : places) {

            Long id = p.getPlaceId();

            var hours = openingHours
                    .findByPlacePlaceIdOrderByDayOfWeekAsc(id);

            Window[] slots = new Window[days];

            int available = 0;

            for (int d = 0; d < days; d++) {

                Window w = openingWindow(
                        hours,
                        plan.getStartDate().plusDays(d)
                );

                if (w != null
                        && w.to() - w.from() >= duration(p)) {

                    slots[d] = w;
                    available++;
                }
            }

            windows.put(id, slots);

            costs.put(
                    id,
                    referenceCost(id, plan)
            );

            availability.put(
                    id,
                    available == 0
                            ? Integer.MAX_VALUE
                            : available
            );
        }

        // BƯỚC 4. Xây dựng ma trận khoảng cách

        Matrix matrix = distanceMatrix.build(
                plan,
                points
        );

        // BƯỚC 5. Phân nhóm địa điểm theo khu vực

        Map<Long, Integer> areas = days > 1
                ? areaOf(matrix, places)
                : Map.of();

        Context ctx = new Context(
                plan,
                origin,
                matrix,
                windows,
                costs,
                areas
        );

        // BƯỚC 6. Sắp xếp theo khả năng mở cửa

        List<Place> byOpening = new ArrayList<>(places);

        byOpening.sort(
                Comparator.<Place>comparingInt(
                        p -> availability.get(p.getPlaceId())
                ).thenComparingInt(
                        p -> origin == null
                                ? 0
                                : matrix.leg(origin, p).planningMinutes()
                )
        );

        // BƯỚC 7. Thử hai phương án phân bổ

        Attempt best = build(
                ctx,
                geographicOrder(
                        places,
                        matrix,
                        availability
                ),
                days
        );

        Attempt other = build(
                ctx,
                byOpening,
                days
        );

        // Ưu tiên phương án xếp được nhiều điểm hơn

        if (other.pending().size() < best.pending().size()

                || (other.pending().size() == best.pending().size()

                && tripScore(ctx, other.days())
                < tripScore(ctx, best.days()))) {

            best = other;
        }

        // BƯỚC 8. Tối ưu phân bổ địa điểm giữa các ngày

        improveAssignment(
                ctx,
                best,
                byOpening
        );

        // BƯỚC 9. Ưu tiên thứ tự ngày theo vị trí xuất phát

        prioritizeDayOrder(
                ctx,
                best.days()
        );

        // BƯỚC 10. Thử xếp lại các điểm còn chờ

        insertRemaining(ctx, best);

        // BƯỚC 11. Hoán đổi nhóm địa điểm giữa các ngày

        if (days > 1) {
            regroup(ctx, best);
        }

        List<List<Visit>> result = new ArrayList<>();

        for (Day day : best.days()) {
            result.add(
                    new ArrayList<>(day.visits())
            );
        }

        // BƯỚC 12. Cảnh báo đi lại giữa các khu vực xa

        if (days > 1) {
            warnRepeatedAreas(result, areas);
        }

        // BƯỚC 13. Xử lý địa điểm chưa xếp được giờ

        for (Place p : best.pending()) {

            boolean canOpen =
                    availability.get(p.getPlaceId())
                            != Integer.MAX_VALUE;

            int d = nearestDay(
                    ctx,
                    p,
                    result,
                    canOpen
            );

            String reason = !"ACTIVE".equals(p.getStatus())
                    ? "Địa điểm chưa hoạt động."
                    : canOpen
                    ? "Chưa tìm được khoảng trống phù hợp với giờ mở cửa và thời gian di chuyển."
                    : "Không có ngày mở cửa đủ lâu để tham quan trong chuyến đi.";

            String note = WARNING
                    + reason
                    + " Điểm này chưa có khung giờ. "
                    + "Hãy đổi giờ, đổi điểm hoặc thêm ngày.";

            result.get(d).add(
                    new Visit(
                            p,
                            null,
                            null,
                            null,
                            costs.get(p.getPlaceId()),
                            note,
                            null
                    )
            );
        }

        // BƯỚC 14. Tổng hợp cảnh báo

        for (int d = 0; d < days; d++) {

            String label = "Ngày " + (d + 1);

            for (String warning : dayWarnings(result.get(d), plan)) {
                warnings.add(
                        label + ": " + warning
                );
            }

            for (Visit v : result.get(d)) {

                if (v.note() != null) {

                    warnings.add(
                            label
                                    + " - "
                                    + v.place().getName()
                                    + ": "
                                    + v.note()
                    );
                }
            }
        }

        // BƯỚC 15. Kiểm tra ngân sách

        BigDecimal total = result.stream()
                .flatMap(Collection::stream)
                .map(Visit::estimatedCost)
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
                result,
                List.copyOf(warnings)
        );
    }

    // =====================================================
    // TẠO VỊ TRÍ XUẤT PHÁT
    // =====================================================

    private Place createOrigin(
            Double lat,
            Double lng
    ) {

        if (lat == null
                || lng == null
                || !Double.isFinite(lat)
                || !Double.isFinite(lng)
                || Math.abs(lat) > 90
                || Math.abs(lng) > 180) {

            return null;
        }

        Place p = new Place();

        p.setPlaceId(Long.MIN_VALUE);
        p.setName("Điểm xuất phát");
        p.setLatitude(lat);
        p.setLongitude(lng);

        return p;
    }

    // =====================================================
    // XÁC ĐỊNH THỨ TỰ PHÂN BỔ THEO ĐỊA LÝ
    // =====================================================

    private List<Place> geographicOrder(
            List<Place> places,
            Matrix matrix,
            Map<Long, Integer> availability
    ) {

        List<Place> left = new ArrayList<>(places);
        List<Place> order = new ArrayList<>();

        while (!left.isEmpty()) {

            Place best = null;

            int fewest = Integer.MAX_VALUE;
            int farthest = -1;

            for (Place p : left) {

                int available = availability.get(p.getPlaceId());

                int distance = order.stream()
                        .mapToInt(q -> matrix.separation(q, p))
                        .min()
                        .orElse(0);

                if (available < fewest

                        || (available == fewest
                        && distance > farthest)) {

                    best = p;
                    fewest = available;
                    farthest = distance;
                }
            }

            order.add(best);
            left.remove(best);
        }

        return order;
    }

    // =====================================================
    // TÍNH ĐIỂM CHO TOÀN BỘ CHUYẾN ĐI
    // Điểm càng thấp thì phương án càng tốt
    // =====================================================

    private double tripScore(
            Context ctx,
            List<Day> days
    ) {

        double score = 0;

        Place previous = ctx.origin();

        for (Day day : days) {

            score += day.score();

            if (day.places().isEmpty()) {
                continue;
            }

            if (previous != null) {

                Leg leg = ctx.matrix().leg(
                        previous,
                        day.places().getFirst()
                );

                double weight =
                        previous == ctx.origin()
                                ? 3.0
                                : 1.0;

                score += (
                        leg.planningMinutes()
                                + Math.max(0, leg.meters()) / 1000.0
                ) * weight;
            }

            previous = day.places().getLast();
        }

        return score;
    }

    // =====================================================
    // KHỞI TẠO PHƯƠNG ÁN LỊCH TRÌNH
    // =====================================================

    private Attempt build(
            Context ctx,
            List<Place> order,
            int days
    ) {

        List<Day> routes = new ArrayList<>();

        for (int i = 0; i < days; i++) {

            routes.add(
                    new Day(
                            List.of(),
                            List.of(),
                            0
                    )
            );
        }

        Attempt attempt = new Attempt(
                routes,
                new ArrayList<>(order)
        );

        insertRemaining(ctx, attempt);

        return attempt;
    }

    // =====================================================
    // THỬ CHÈN ĐỊA ĐIỂM VÀO TỪNG NGÀY
    // =====================================================

    private void insertRemaining(
            Context ctx,
            Attempt attempt
    ) {

        List<Day> days = attempt.days();

        Iterator<Place> pending =
                attempt.pending().iterator();

        while (pending.hasNext()) {

            Place place = pending.next();

            int bestIndex = -1;

            Day best = null;

            double bestScore =
                    Double.POSITIVE_INFINITY;

            for (int d = 0; d < days.size(); d++) {

                if (ctx.windows()
                        .get(place.getPlaceId())[d] == null) {

                    continue;
                }

                Day old = days.get(d);

                // Thử mọi vị trí trong ngày

                for (int i = 0;
                     i <= old.places().size();
                     i++) {

                    List<Place> candidate =
                            new ArrayList<>(old.places());

                    candidate.add(i, place);

                    Day route = scheduleDay(
                            ctx,
                            candidate,
                            d
                    );

                    if (route == null) {
                        continue;
                    }

                    days.set(d, route);

                    double score = tripScore(
                            ctx,
                            days
                    );

                    days.set(d, old);

                    if (score < bestScore) {

                        bestIndex = d;
                        bestScore = score;
                        best = route;
                    }
                }
            }

            if (bestIndex >= 0) {

                days.set(bestIndex, best);

                pending.remove();
            }
        }
    }

    // =====================================================
    // KIỂM TRA HAI ĐIỂM CÓ THUỘC CÙNG KHU VỰC
    // =====================================================

    private boolean closeBothWays(
            Matrix matrix,
            Place a,
            Place b
    ) {

        Integer ab = matrix.leg(a, b).minutes();
        Integer ba = matrix.leg(b, a).minutes();

        // Chỉ gom nhóm khi có dữ liệu cả hai chiều

        return ab != null
                && ba != null
                && Math.max(ab, ba) <= LOCAL_MINUTES;
    }

    // =====================================================
    // PHÂN NHÓM ĐỊA ĐIỂM THEO KHU VỰC
    // =====================================================

    private Map<Long, Integer> areaOf(
            Matrix matrix,
            List<Place> places
    ) {

        List<List<Place>> groups = new ArrayList<>();

        Map<Long, Integer> ids = new HashMap<>();

        for (Place p : places.stream()
                .sorted(Comparator.comparing(Place::getPlaceId))
                .toList()) {

            int k = 0;

            // Kiểm tra khoảng cách với tất cả điểm trong nhóm

            while (k < groups.size()

                    && !groups.get(k).stream()
                    .allMatch(q -> closeBothWays(matrix, p, q))) {

                k++;
            }

            if (k == groups.size()) {
                groups.add(new ArrayList<>());
            }

            groups.get(k).add(p);

            ids.put(
                    p.getPlaceId(),
                    k
            );
        }

        return ids;
    }

    // =====================================================
    // TỐI ƯU PHÂN BỔ GIỮA CÁC NGÀY
    // =====================================================

    private void improveAssignment(
            Context ctx,
            Attempt plan,
            List<Place> byOpening
    ) {

        List<Day> days = plan.days();

        if (days.size() < 2) {
            return;
        }

        // Thử di chuyển từng địa điểm

        for (int round = 0; round < 3; round++) {

            if (!moveOnePlace(ctx, days)) {
                break;
            }
        }

        // Gom cả những điểm chưa xếp được giờ

        Map<Integer, List<Place>> groups =
                new LinkedHashMap<>();

        for (Place p : byOpening) {

            int area = ctx.areas()
                    .get(p.getPlaceId());

            groups.computeIfAbsent(
                    area,
                    k -> new ArrayList<>()
            ).add(p);
        }

        // Thử dành riêng một ngày cho mỗi khu vực

        if (groups.size() != days.size()) {
            return;
        }

        List<Map<Integer, Day>> options =
                new ArrayList<>();

        for (var group : groups.values()) {

            Map<Integer, Day> available =
                    new LinkedHashMap<>();

            for (int d = 0; d < days.size(); d++) {

                Day route = areaDay(
                        ctx,
                        group,
                        d
                );

                if (route != null) {
                    available.put(d, route);
                }
            }

            if (available.isEmpty()) {
                return;
            }

            options.add(available);
        }

        // Ưu tiên khu vực có ít ngày phù hợp nhất

        options.sort(
                Comparator.comparingInt(Map::size)
        );

        List<Day> trial = new ArrayList<>(
                Collections.nCopies(days.size(), null)
        );

        for (var available : options) {

            var choice = available.entrySet().stream()

                    .filter(e -> trial.get(e.getKey()) == null)

                    .min(Comparator.comparingDouble(
                            e -> e.getValue().score()
                    ))

                    .orElse(null);

            if (choice == null) {
                return;
            }

            trial.set(
                    choice.getKey(),
                    choice.getValue()
            );
        }

        // So sánh với phương án hiện tại

        if (!plan.pending().isEmpty()

                || tripScore(ctx, trial) + 0.01
                < tripScore(ctx, days)) {

            Collections.copy(days, trial);

            plan.pending().clear();
        }
    }

    // =====================================================
    // THỬ DI CHUYỂN MỘT ĐỊA ĐIỂM SANG NGÀY KHÁC
    // =====================================================

    private boolean moveOnePlace(
            Context ctx,
            List<Day> days
    ) {

        double before = tripScore(ctx, days);

        for (int from = 0;
             from < days.size();
             from++) {

            Day source = days.get(from);

            for (int i = 0;
                 i < source.places().size();
                 i++) {

                List<Place> left =
                        new ArrayList<>(source.places());

                Place moving = left.remove(i);

                Day shorter = scheduleDay(
                        ctx,
                        left,
                        from
                );

                if (shorter == null) {
                    continue;
                }

                for (int to = 0;
                     to < days.size();
                     to++) {

                    if (to == from) {
                        continue;
                    }

                    Day target = days.get(to);

                    for (int pos = 0;
                         pos <= target.places().size();
                         pos++) {

                        List<Place> added =
                                new ArrayList<>(target.places());

                        added.add(pos, moving);

                        Day longer = scheduleDay(
                                ctx,
                                added,
                                to
                        );

                        if (longer == null) {
                            continue;
                        }

                        days.set(from, shorter);
                        days.set(to, longer);

                        if (tripScore(ctx, days)
                                + 0.01 < before) {

                            return true;
                        }

                        days.set(from, source);
                        days.set(to, target);
                    }
                }
            }
        }

        return false;
    }

    // =====================================================
    // SẮP XẾP THỨ TỰ NGÀY THEO VỊ TRÍ XUẤT PHÁT
    // =====================================================

    private void prioritizeDayOrder(
            Context ctx,
            List<Day> days
    ) {

        Place previous = ctx.origin();

        if (previous == null) {
            return;
        }

        for (int d = 0; d < days.size(); d++) {

            Day current = days.get(d);

            int bestMinutes =
                    current.places().isEmpty()
                            ? Integer.MAX_VALUE
                            : ctx.matrix().leg(
                            previous,
                            current.places().getFirst()
                    ).planningMinutes();

            double bestScore = tripScore(ctx, days);

            int bestIndex = d;

            Day first = current;
            Day second = null;

            for (int next = d + 1;
                 next < days.size();
                 next++) {

                Day later = days.get(next);

                if (later.places().isEmpty()) {
                    continue;
                }

                Day a = scheduleDay(
                        ctx,
                        later.places(),
                        d
                );

                Day b = scheduleDay(
                        ctx,
                        current.places(),
                        next
                );

                if (a == null || b == null) {
                    continue;
                }

                int minutes = ctx.matrix().leg(
                        previous,
                        a.places().getFirst()
                ).planningMinutes();

                days.set(d, a);
                days.set(next, b);

                double score = tripScore(ctx, days);

                days.set(d, current);
                days.set(next, later);

                if (minutes < bestMinutes

                        || (minutes == bestMinutes
                        && score < bestScore)) {

                    bestMinutes = minutes;
                    bestScore = score;
                    bestIndex = next;
                    first = a;
                    second = b;
                }
            }

            if (bestIndex != d) {

                days.set(d, first);
                days.set(bestIndex, second);
            }

            if (!first.places().isEmpty()) {
                previous = first.places().getLast();
            }
        }
    }

    // =====================================================
    // KIỂM TRA CHẶNG DI CHUYỂN DÀI
    // =====================================================

    private boolean longLeg(Visit v) {

        return v.hasTimeSlot()
                && v.travelMinutes() != null
                && v.travelMinutes() > FAR_MINUTES;
    }

    // =====================================================
    // TỐI ƯU CÁC ĐỊA ĐIỂM TRONG CÙNG KHU VỰC
    // =====================================================

    private Day areaDay(
            Context ctx,
            List<Place> group,
            int d
    ) {

        List<Place> order = new ArrayList<>(group);

        for (Place p : order) {

            if (ctx.windows()
                    .get(p.getPlaceId())[d] == null) {

                return null;
            }
        }

        // Ưu tiên điểm đóng cửa sớm

        order.sort(
                Comparator.comparingInt(
                        p -> ctx.windows()
                                .get(p.getPlaceId())[d]
                                .to()
                )
        );

        Day route = new Day(
                List.of(),
                List.of(),
                0
        );

        for (Place p : order) {

            Day best = null;

            for (int i = 0;
                 i <= route.places().size();
                 i++) {

                List<Place> trial =
                        new ArrayList<>(route.places());

                trial.add(i, p);

                Day next = scheduleDay(
                        ctx,
                        trial,
                        d
                );

                if (next != null

                        && (best == null
                        || next.score() < best.score())) {

                    best = next;
                }
            }

            if (best == null) {
                return scheduleDay(ctx, group, d);
            }

            route = best;
        }

        return route;
    }

    // =====================================================
    // TÍNH TỔNG THỜI GIAN DI CHUYỂN TRONG NGÀY
    // =====================================================

    private long travelMinutes(Day day) {

        return day.visits().stream()
                .map(Visit::travelMinutes)
                .filter(Objects::nonNull)
                .mapToLong(Integer::longValue)
                .sum();
    }

    // =====================================================
    // THỬ PHÂN TÁCH HAI KHU VỰC VÀO HAI NGÀY
    // =====================================================

    private Split trySplit(
            Context ctx,
            List<Day> days,
            int i,
            int j,
            List<Place> x,
            List<Place> y,
            boolean addsStops
    ) {

        long oldTravel =
                travelMinutes(days.get(i))
                        + travelMinutes(days.get(j));

        Split best = null;

        // Thử cả hai cách gán khu vực vào ngày

        for (boolean reverse : new boolean[]{false, true}) {

            Day a = areaDay(
                    ctx,
                    reverse ? y : x,
                    i
            );

            if (a == null) {
                continue;
            }

            Day b = areaDay(
                    ctx,
                    reverse ? x : y,
                    j
            );

            if (b == null) {
                continue;
            }

            if (!addsStops

                    && travelMinutes(a) + travelMinutes(b)
                    >= oldTravel) {

                continue;
            }

            List<Day> candidate =
                    new ArrayList<>(days);

            candidate.set(i, a);
            candidate.set(j, b);

            double score = tripScore(ctx, candidate);

            if (best == null || score < best.score()) {

                best = new Split(
                        a,
                        b,
                        score
                );
            }
        }

        return best;
    }

    // =====================================================
    // HOÁN ĐỔI CẢ NHÓM ĐỊA ĐIỂM GIỮA CÁC NGÀY
    // =====================================================

    private void regroup(
            Context ctx,
            Attempt plan
    ) {

        Map<Long, Integer> ids = ctx.areas();

        List<Day> days = plan.days();

        for (int i = 0; i < days.size(); i++) {

            for (int j = i + 1;
                 j < days.size();
                 j++) {

                Day left = days.get(i);
                Day right = days.get(j);

                boolean repeated =
                        left.visits().stream()
                                .anyMatch(this::longLeg)

                                && right.visits().stream()
                                .anyMatch(this::longLeg);

                if (!repeated && plan.pending().isEmpty()) {
                    continue;
                }

                Map<Integer, List<Place>> buckets =
                        new LinkedHashMap<>();

                for (Day day : List.of(left, right)) {

                    for (Place p : day.places()) {

                        int area = ids.get(p.getPlaceId());

                        buckets.computeIfAbsent(
                                area,
                                k -> new ArrayList<>()
                        ).add(p);
                    }
                }

                if (buckets.size() != 2) {
                    continue;
                }

                var groups = new ArrayList<>(buckets.values());

                List<Place> x = groups.getFirst();
                List<Place> y = groups.getLast();

                if (!repeated

                        && ctx.matrix().separation(
                        x.getFirst(),
                        y.getFirst()
                ) <= FAR_MINUTES) {

                    continue;
                }

                // Thử đưa các điểm đang chờ vào nhóm phù hợp

                List<Place> extra = new ArrayList<>();

                List<Place> moreX = new ArrayList<>(x);
                List<Place> moreY = new ArrayList<>(y);

                for (Place p : plan.pending()) {

                    Window[] w = ctx.windows()
                            .get(p.getPlaceId());

                    List<Place> group = buckets.get(
                            ids.get(p.getPlaceId())
                    );

                    if (group == null

                            || !"ACTIVE".equals(p.getStatus())

                            || (w[i] == null && w[j] == null)) {

                        continue;
                    }

                    (group == x ? moreX : moreY).add(p);

                    extra.add(p);
                }

                Split split = extra.isEmpty()
                        ? null
                        : trySplit(
                        ctx,
                        days,
                        i,
                        j,
                        moreX,
                        moreY,
                        true
                );

                // Chỉ loại khỏi danh sách chờ khi đã xếp thành công

                if (split != null) {

                    Set<Long> placed = new HashSet<>();

                    for (Place p : extra) {
                        placed.add(p.getPlaceId());
                    }

                    plan.pending().removeIf(
                            p -> placed.contains(p.getPlaceId())
                    );

                } else if (repeated) {

                    split = trySplit(
                            ctx,
                            days,
                            i,
                            j,
                            x,
                            y,
                            false
                    );
                }

                if (split != null) {

                    days.set(i, split.first());
                    days.set(j, split.second());
                }
            }
        }
    }

    // =====================================================
    // CẢNH BÁO DI CHUYỂN LẶP LẠI GIỮA HAI KHU VỰC XA
    // =====================================================

    private void warnRepeatedAreas(
            List<List<Visit>> days,
            Map<Long, Integer> ids
    ) {

        Map<AreaPair, Map<Integer, Integer>> crossings =
                new LinkedHashMap<>();

        for (int d = 0; d < days.size(); d++) {

            List<Visit> day = days.get(d);

            for (int k = 1; k < day.size(); k++) {

                Visit from = day.get(k - 1);
                Visit to = day.get(k);

                if (!from.hasTimeSlot() || !longLeg(to)) {
                    continue;
                }

                int a = ids.get(from.place().getPlaceId());
                int b = ids.get(to.place().getPlaceId());

                if (a == b) {
                    continue;
                }

                // A tới B và B tới A được tính là cùng một cặp khu vực

                AreaPair pair = new AreaPair(
                        Math.min(a, b),
                        Math.max(a, b)
                );

                crossings.computeIfAbsent(
                        pair,
                        key -> new LinkedHashMap<>()
                ).putIfAbsent(d, k);
            }
        }

        for (var dates : crossings.values()) {

            if (dates.size() < 2) {
                continue;
            }

            var sample = dates.entrySet()
                    .iterator()
                    .next();

            List<Visit> firstDay =
                    days.get(sample.getKey());

            String a = firstDay.get(
                    sample.getValue() - 1
            ).place().getName();

            String b = firstDay.get(
                    sample.getValue()
            ).place().getName();

            String dayNumbers = String.join(
                    ", ",
                    dates.keySet().stream()
                            .map(d -> Integer.toString(d + 1))
                            .toList()
            );

            String message =
                    " Lịch có chặng dài giữa khu vực "
                            + a
                            + " và khu vực "
                            + b
                            + " vào các ngày "
                            + dayNumbers
                            + ". Hãy kiểm tra giờ mở cửa và cân nhắc gom các điểm cùng khu vào một ngày.";

            for (var entry : dates.entrySet()) {

                List<Visit> day = days.get(entry.getKey());

                int k = entry.getValue();

                Visit v = day.get(k);

                String note = Objects.requireNonNullElse(
                        v.note(),
                        "[Cảnh báo lịch trình]"
                ) + message;

                day.set(
                        k,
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
    }

    // =====================================================
    // XẾP LỊCH CHI TIẾT TRONG MỘT NGÀY
    // =====================================================

    private Day scheduleDay(
            Context ctx,
            List<Place> places,
            int dayIndex
    ) {

        List<Visit> visits = new ArrayList<>();

        Place previous = null;

        int cursor = DAY_START;

        double score = 0;

        long totalTravel = 0;

        for (Place p : places) {

            Window w = ctx.windows()
                    .get(p.getPlaceId())[dayIndex];

            if (w == null
                    || !"ACTIVE".equals(p.getStatus())) {

                return null;
            }

            Leg leg = previous == null

                    ? new Leg(0, 0, false)

                    : ctx.matrix().leg(previous, p);

            int travel = leg.planningMinutes();

            long arrival = (long) cursor + travel;

            if (arrival >= DAY_END) {
                return null;
            }

            int length = duration(p);

            int start = Math.max(
                    (int) arrival,
                    w.from()
            );

            // Ưu tiên khung giờ ăn uống

            if (isFood(p)) {

                start = preferredMealStart(
                        start,
                        length,
                        w.to()
                );
            }

            int end = start + length;

            // Kiểm tra giờ đóng cửa và giờ kết thúc ngày

            if (end > w.to() || end > DAY_END) {
                return null;
            }

            List<String> notes = new ArrayList<>();

            if (leg.minutes() == null) {

                notes.add(
                        "Thiếu tọa độ để tính thời gian di chuyển. Lịch tạm dành "
                                + UNKNOWN_LEG_BUFFER_MINUTES
                                + " phút dự phòng cho chặng này."
                );

            } else {

                totalTravel += leg.minutes();

                if (travel > FAR_MINUTES) {

                    notes.add(
                            "Chặng di chuyển dài, khoảng "
                                    + travel
                                    + " phút."
                    );

                    score += (travel - FAR_MINUTES) * 3.0;
                }

                if (leg.estimated()) {

                    notes.add(
                            "Thời gian di chuyển chỉ là ước lượng, chưa có dữ liệu tuyến đường phù hợp."
                    );
                }
            }

            if (isFood(p) && !isMealTime(start)) {

                notes.add(
                        "Địa điểm ăn uống nằm ngoài khung giờ ăn được đề xuất."
                );

                score += 45;
            }

            // Tính điểm thời gian chờ và thời gian di chuyển

            score += (start - arrival) * 0.25
                    + travel
                    + Math.max(0, leg.meters()) / 1000.0;

            String note = notes.isEmpty()
                    ? null
                    : WARNING + String.join(" ", notes);

            visits.add(
                    new Visit(
                            p,
                            toTime(start),
                            toTime(end),
                            leg.minutes(),
                            ctx.costs().get(p.getPlaceId()),
                            note,
                            leg.distanceMeters()
                    )
            );

            // Nghỉ giữa hai hoạt động

            cursor = end + REST_MINUTES;

            previous = p;
        }

        // Tính khoảng cách lớn nhất giữa các địa điểm

        int diameter = 0;

        int n = places.size();

        for (int i = 0; i < n; i++) {

            for (int j = i + 1; j < n; j++) {

                diameter = Math.max(
                        diameter,
                        ctx.matrix().separation(
                                places.get(i),
                                places.get(j)
                        )
                );
            }
        }

        // Phạt khi nhiều địa điểm xa nhau nằm trong cùng ngày

        score += Math.max(0, diameter - 40)
                * 4.0
                * Math.max(0, n - 1);

        // Phạt khi tổng thời gian di chuyển quá lớn

        score += Math.max(
                0,
                totalTravel - DAILY_TRAVEL_WARNING
        ) * 2.0;

        // Cân bằng số lượng hoạt động theo nhịp độ

        int excess = Math.max(
                0,
                n - preferredDailyCount(ctx.plan())
        );

        score += 4.0 * n * n
                + 15.0 * excess * excess;

        return new Day(
                places,
                visits,
                score
        );
    }

    // =====================================================
    // KHUNG GIỜ ĂN UỐNG
    // =====================================================

    private int preferredMealStart(
            int earliest,
            int duration,
            int closing
    ) {

        for (int[] meal : MEALS) {

            int start = Math.max(
                    earliest,
                    meal[0]
            );

            if (start <= meal[1]

                    && start + duration <= closing

                    && start - earliest <= 60) {

                return start;
            }
        }

        return earliest;
    }

    private boolean isMealTime(int minutes) {

        for (int[] meal : MEALS) {

            if (minutes >= meal[0]
                    && minutes <= meal[1]) {

                return true;
            }
        }

        return false;
    }

    // =====================================================
    // PHÂN LOẠI ĐỊA ĐIỂM
    // =====================================================

    private String categoryGroup(Place p) {

        PlaceCategory category = p.getCategory();

        if (category == null) {
            return "";
        }

        if (category.getParent() != null) {
            category = category.getParent();
        }

        return Objects.toString(
                category.getCode(),
                ""
        ).toLowerCase(Locale.ROOT);
    }

    private boolean isFood(Place p) {

        String group = categoryGroup(p);

        return group.contains("fnb")
                || group.contains("food")
                || group.contains("restaurant");
    }

    // =====================================================
    // THỜI LƯỢNG THAM QUAN
    // =====================================================

    private int duration(Place p) {

        String code = p.getCategory() == null
                ? ""
                : Objects.toString(
                p.getCategory().getCode(),
                ""
        ).toLowerCase(Locale.ROOT);

        if (code.contains("cafe")
                || code.contains("coffee")) {

            return 45;
        }

        if (isFood(p)) {
            return 75;
        }

        String group = categoryGroup(p);

        if (group.contains("shopping")) {
            return 90;
        }

        if (group.contains("lodging")) {
            return 60;
        }

        return 120;
    }

    // =====================================================
    // KIỂM TRA GIỜ MỞ CỬA
    // =====================================================

    private Window openingWindow(
            List<PlaceOpeningHour> hours,
            LocalDate date
    ) {

        if (hours.isEmpty()) {

            return new Window(
                    DAY_START,
                    DAY_END
            );
        }

        PlaceOpeningHour h = hours.stream()

                .filter(row -> row.getDayOfWeek() != null

                        && row.getDayOfWeek()
                        == date.getDayOfWeek().getValue())

                .findFirst()
                .orElse(null);

        if (h == null
                || Boolean.TRUE.equals(h.getIsClosed())) {

            return null;
        }

        int from = h.getOpenTime() == null
                ? DAY_START
                : toMinutes(h.getOpenTime());

        int to = h.getCloseTime() == null
                ? DAY_END
                : toMinutes(h.getCloseTime());

        // Địa điểm mở cửa qua đêm

        if (to < from) {
            to = 24 * 60;
        }

        from = Math.max(from, DAY_START);

        to = Math.min(to, DAY_END);

        return to > from
                ? new Window(from, to)
                : null;
    }

    // =====================================================
    // TÌM NGÀY PHÙ HỢP CHO ĐỊA ĐIỂM ĐANG CHỜ
    // =====================================================

    private int nearestDay(
            Context ctx,
            Place place,
            List<List<Visit>> days,
            boolean canOpen
    ) {

        int best = 0;

        double bestScore =
                Double.POSITIVE_INFINITY;

        for (int d = 0; d < days.size(); d++) {

            if (canOpen

                    && ctx.windows()
                    .get(place.getPlaceId())[d] == null) {

                continue;
            }

            int distance = 0;

            for (Visit v : days.get(d)) {

                distance = Math.max(
                        distance,
                        ctx.matrix().separation(
                                v.place(),
                                place
                        )
                );
            }

            double score =
                    distance
                            + days.get(d).size() * 5.0;

            if (score < bestScore) {

                bestScore = score;

                best = d;
            }
        }

        return best;
    }

    // =====================================================
    // TỔNG HỢP CẢNH BÁO THEO NGÀY
    // =====================================================

    public List<String> dayWarnings(
            List<Visit> visits,
            TravelPlan plan
    ) {

        List<String> warnings = new ArrayList<>();

        if (visits.isEmpty()) {

            warnings.add(
                    "Ngày này chưa có địa điểm tham quan."
            );

            return warnings;
        }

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
                            + " địa điểm chưa có khung giờ phù hợp. Vui lòng điều chỉnh."
            );
        }

        return warnings;
    }

    // =====================================================
    // NHỊP ĐỘ DU LỊCH
    // =====================================================

    private int preferredDailyCount(TravelPlan plan) {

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

    // =====================================================
    // TÍNH CHI PHÍ DỰ KIẾN
    // =====================================================

    private BigDecimal referenceCost(
            Long placeId,
            TravelPlan plan
    ) {

        String currency = Objects.toString(
                plan.getCurrency(),
                "VND"
        );

        PlacePrice price = prices
                .findByPlacePlaceIdOrderByPriceIdAsc(placeId)
                .stream()

                .filter(p -> p.getAmount() != null

                        && currency.equals(
                        p.getCurrency()
                ))

                .min(
                        Comparator.comparing(
                                PlacePrice::getAmount
                        )
                )

                .orElse(null);

        if (price == null) {
            return null;
        }

        String type = Objects.toString(
                price.getPriceType(),
                ""
        ).toUpperCase(Locale.ROOT);

        boolean perPerson =
                type.contains("TICKET")
                        || type.contains("MEAL")
                        || type.contains("PERSON");

        int size = plan.getGroupSize() == null
                ? 1
                : plan.getGroupSize();

        return perPerson

                ? price.getAmount().multiply(
                BigDecimal.valueOf(size)
        )

                : price.getAmount();
    }

    // =====================================================
    // CHUYỂN ĐỔI THỜI GIAN
    // =====================================================

    private int toMinutes(LocalTime time) {

        return time.getHour() * 60
                + time.getMinute();
    }

    private LocalTime toTime(int minutes) {

        return LocalTime.of(
                minutes / 60,
                minutes % 60
        );
    }
}