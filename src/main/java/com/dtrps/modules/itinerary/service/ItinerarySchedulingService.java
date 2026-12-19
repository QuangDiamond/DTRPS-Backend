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

@Service
public class ItinerarySchedulingService {

    private static final int DAY_START = 8 * 60;
    private static final int DAY_END = 20 * 60;
    private static final int REST_MINUTES = 15;

    private static final int[][] MEALS = {
            {480, 570},
            {660, 810},
            {1050, 1140}
    };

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

    // =====================================================
    // THÔNG TIN MỘT HOẠT ĐỘNG TRONG LỊCH TRÌNH
    // =====================================================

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

    // Dữ liệu riêng của từng lần tạo lịch trình

    private record Context(
            TravelPlan plan,
            Place origin,
            Matrix matrix,
            Map<Long, Window[]> windows,
            Map<Long, BigDecimal> costs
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

        int days = (int) count;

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

        // BƯỚC 3. Lấy giờ mở cửa và chi phí địa điểm

        Map<Long, Window[]> windows = new HashMap<>();

        Map<Long, BigDecimal> costs = new HashMap<>();

        Map<Long, Integer> availability = new HashMap<>();

        for (Place p : places) {

            Long id = p.getPlaceId();

            var hours =
                    openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(id);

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

        Context ctx = new Context(
                plan,
                origin,
                matrix,
                windows,
                costs
        );

        // BƯỚC 5. Thử hai phương án phân bổ

        List<Place> byOpening = new ArrayList<>(places);

        byOpening.sort(
                Comparator.<Place>comparingInt(
                        p -> availability.get(p.getPlaceId())
                ).thenComparingInt(
                        p -> origin == null
                                ? 0
                                : matrix.leg(
                                origin,
                                p
                        ).planningMinutes()
                )
        );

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

        // Ưu tiên phương án có nhiều địa điểm được xếp giờ hơn

        if (other.pending().size() < best.pending().size()

                || (other.pending().size() == best.pending().size()

                && tripScore(ctx, other.days())
                < tripScore(ctx, best.days()))) {

            best = other;
        }

        // BƯỚC 6. Cân bằng lại địa điểm giữa các ngày

        improveAssignment(
                ctx,
                best.days()
        );

        // BƯỚC 7. Ưu tiên thứ tự các ngày theo vị trí xuất phát

        prioritizeDayOrder(
                ctx,
                best.days()
        );

        // BƯỚC 8. Thử xếp lại các địa điểm còn chờ

        insertRemaining(ctx, best);

        List<List<Visit>> result = new ArrayList<>();

        for (Day day : best.days()) {

            result.add(
                    new ArrayList<>(day.visits())
            );
        }

        // BƯỚC 9. Xử lý các địa điểm chưa có khung giờ

        for (Place p : best.pending()) {

            boolean canOpen =
                    availability.get(p.getPlaceId())
                            != Integer.MAX_VALUE;

            int day = nearestDay(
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

            String note =
                    "[Cảnh báo lịch trình] "
                            + reason
                            + " Điểm này chưa có khung giờ. "
                            + "Hãy đổi giờ, đổi điểm hoặc thêm ngày.";

            result.get(day).add(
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

        // BƯỚC 10. Tổng hợp cảnh báo

        for (int d = 0; d < days; d++) {

            String label = "Ngày " + (d + 1);

            for (String warning :
                    dayWarnings(result.get(d), plan)) {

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

        // BƯỚC 11. Kiểm tra tổng ngân sách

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
                            + total.subtract(
                            plan.getBudget()
                    ).toPlainString()
                            + " "
                            + plan.getCurrency()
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

                int available =
                        availability.get(p.getPlaceId());

                int distance = order.stream()
                        .mapToInt(
                                q -> matrix.separation(q, p)
                        )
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
    // ĐIỂM CÀNG THẤP THÌ PHƯƠNG ÁN CÀNG TỐT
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
                                + Math.max(
                                0,
                                leg.meters()
                        ) / 1000.0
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

                // Bỏ qua ngày địa điểm không mở cửa đủ lâu

                if (ctx.windows()
                        .get(place.getPlaceId())[d] == null) {

                    continue;
                }

                Day old = days.get(d);

                // Thử chèn vào mọi vị trí trong ngày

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

            // Chỉ thêm khi tìm được vị trí phù hợp

            if (bestIndex >= 0) {

                days.set(bestIndex, best);

                pending.remove();
            }
        }
    }

    // =====================================================
    // CÂN BẰNG LẠI GIỮA CÁC NGÀY
    // =====================================================

    private void improveAssignment(
            Context ctx,
            List<Day> days
    ) {

        // Giới hạn số vòng để tránh chạy quá lâu

        for (int round = 0; round < 3; round++) {

            if (!moveOnePlace(ctx, days)) {
                break;
            }
        }
    }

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

                        // Giữ phương án mới nếu tốt hơn

                        if (tripScore(ctx, days)
                                + 0.01 < before) {

                            return true;
                        }

                        // Khôi phục phương án cũ

                        days.set(from, source);

                        days.set(to, target);
                    }
                }
            }
        }

        return false;
    }

    // =====================================================
    // SẮP XẾP THỨ TỰ NGÀY THEO VỊ TRÍ GPS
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

            double bestScore = tripScore(
                    ctx,
                    days
            );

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

                // Kiểm tra lại giờ mở cửa của cả hai ngày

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

            // Điểm đầu tiên trong ngày

            Leg leg = previous == null

                    ? new Leg(
                    0,
                    0,
                    false
            )

                    : ctx.matrix().leg(
                    previous,
                    p
            );

            // Dùng thời gian dự phòng nếu thiếu tọa độ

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

            // Không cho phép tràn giờ mở cửa hoặc sang ngày khác

            if (end > w.to()
                    || end > DAY_END) {

                return null;
            }

            List<String> notes = new ArrayList<>();

            if (leg.minutes() == null) {

                notes.add(
                        "Thiếu tọa độ để tính thời gian di chuyển. "
                                + "Lịch tạm dành "
                                + TravelDistanceMatrixService.UNKNOWN_LEG_BUFFER_MINUTES
                                + " phút dự phòng cho chặng này."
                );

            } else {

                // Chỉ cộng thời gian di chuyển có dữ liệu

                totalTravel += leg.minutes();

                if (travel > TravelDistanceMatrixService.FAR_MINUTES) {

                    notes.add(
                            "Chặng di chuyển dài, khoảng "
                                    + travel
                                    + " phút."
                    );

                    score += (
                            travel
                                    - TravelDistanceMatrixService.FAR_MINUTES
                    ) * 3.0;
                }

                if (leg.estimated()) {

                    notes.add(
                            "Thời gian di chuyển chỉ là ước lượng, "
                                    + "chưa có dữ liệu tuyến đường phù hợp."
                    );
                }
            }

            if (isFood(p) && !isMealTime(start)) {

                notes.add(
                        "Địa điểm ăn uống nằm ngoài khung giờ ăn được đề xuất."
                );

                score += 45;
            }

            // Tính điểm dựa trên thời gian chờ,
            // thời gian di chuyển và khoảng cách

            score += (start - arrival) * 0.25
                    + travel
                    + Math.max(
                    0,
                    leg.meters()
            ) / 1000.0;

            String note = notes.isEmpty()

                    ? null

                    : "[Cảnh báo lịch trình] "
                    + String.join(" ", notes);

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

            // Nghỉ 15 phút giữa hai hoạt động

            cursor = end + REST_MINUTES;

            previous = p;
        }

        // Tìm khoảng cách thời gian lớn nhất giữa các điểm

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

        // Phạt khi dồn nhiều địa điểm xa nhau vào cùng một ngày

        score += Math.max(
                0,
                diameter - 40
        ) * 4.0 * Math.max(0, n - 1);

        // Phạt khi tổng thời gian di chuyển quá 120 phút

        score += Math.max(
                0,
                totalTravel
                        - TravelDistanceMatrixService.DAILY_TRAVEL_WARNING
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
    // THỜI GIAN THAM QUAN TỪNG LOẠI ĐỊA ĐIỂM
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

        // Khi địa điểm chưa có dữ liệu giờ mở cửa

        if (hours.isEmpty()) {

            return new Window(
                    DAY_START,
                    DAY_END
            );
        }

        PlaceOpeningHour h = hours.stream()
                .filter(
                        row -> row.getDayOfWeek() != null

                                && row.getDayOfWeek()
                                == date.getDayOfWeek().getValue()
                )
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

        // Trường hợp địa điểm mở cửa qua đêm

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

            // Nếu có ngày mở cửa thì ưu tiên ngày đó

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

        // Cảnh báo nếu tổng thời gian di chuyển quá lớn

        if (travel > TravelDistanceMatrixService.DAILY_TRAVEL_WARNING) {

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
                .filter(
                        p -> p.getAmount() != null

                                && currency.equals(
                                p.getCurrency()
                        )
                )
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