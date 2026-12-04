package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.PlanPlace;
import com.dtrps.modules.itinerary.entity.TravelPlan;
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
            int travelMinutes,
            BigDecimal estimatedCost,
            String note,
            Long travelDistanceMeters
    ) {

        Visit(
                Place place,
                LocalTime start,
                LocalTime end,
                int travelMinutes,
                BigDecimal estimatedCost,
                String note
        ) {
            this(
                    place,
                    start,
                    end,
                    travelMinutes,
                    estimatedCost,
                    note,
                    null
            );
        }

        Visit(
                Place place,
                LocalTime start,
                LocalTime end,
                int travelMinutes,
                BigDecimal estimatedCost
        ) {
            this(
                    place,
                    start,
                    end,
                    travelMinutes,
                    estimatedCost,
                    null,
                    null
            );
        }
    }

    public record Schedule(
            List<List<Visit>> days,
            List<String> warnings
    ) {}

    private record OpeningWindow(int from, int to) {}

    private record DayRoute(
            List<Visit> visits,
            double score
    ) {}

    private record Insertion(
            int dayIndex,
            List<Place> places,
            DayRoute route,
            double score
    ) {}

    private record Attempt(
            List<List<Place>> assigned,
            List<DayRoute> routes,
            List<Place> remaining
    ) {}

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

        long requestedDays = ChronoUnit.DAYS.between(
                plan.getStartDate(),
                plan.getEndDate()
        ) + 1;

        // Chỉ chặn dữ liệu đầu vào không hợp lệ.
        // Không chặn vì địa điểm xa hoặc lịch trình quá dày.

        if (requestedDays < 1 || requestedDays > 60) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Chuyến đi cần từ 1 đến 60 ngày."
            );
        }

        if (selected == null || selected.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Hãy chọn ít nhất một địa điểm."
            );
        }

        int dayCount = (int) requestedDays;

        List<Place> places = selected.stream()
                .map(PlanPlace::getPlace)
                .filter(Objects::nonNull)
                .toList();

        List<String> warnings = new ArrayList<>();
        Place origin = createOrigin(
                originLatitude,
                originLongitude
        );

        if (origin == null) {
            warnings.add(
                    "Chưa xác định được vị trí xuất phát. "
                            + "Lịch trình được sắp xếp "
                            + "dựa trên các địa điểm đã chọn."
            );
        }

        Map<Long, List<PlaceOpeningHour>> hoursCache =
                new HashMap<>();

        Map<Long, BigDecimal> costCache =
                new HashMap<>();

        Map<Long, Integer> availableDays =
                new HashMap<>();

        // Cache dữ liệu trước khi chạy thuật toán.

        for (Place place : places) {

            hoursCache.put(
                    place.getPlaceId(),
                    openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(
                            place.getPlaceId()
                    )
            );

            costCache.put(
                    place.getPlaceId(),
                    referenceCost(place.getPlaceId(), plan)
            );

            int count = 0;

            for (int d = 0; d < dayCount; d++) {

                LocalDate date = plan.getStartDate().plusDays(d);

                OpeningWindow window = openingWindow(
                        place,
                        date,
                        hoursCache
                );

                if (window != null
                        && window.to() - window.from()
                        >= visitDurationMinutes(place)) {

                    count++;
                }
            }

            availableDays.put(place.getPlaceId(), count);
        }

        // BƯỚC 1: Xây dựng Distance Matrix.

        List<Place> matrixPlaces =
                new ArrayList<>(places);

        if (origin != null) {
            matrixPlaces.add(0, origin);
        }

        TravelDistanceMatrixService.Matrix matrix =
                distanceMatrix.build(
                        plan,
                        matrixPlaces
                );

        // BƯỚC 2: Thử nhiều thứ tự phân bổ.

        List<Place> geographicOrder =
                geographicOrder(places, matrix, availableDays);

        List<Place> openingOrder =
                new ArrayList<>(places);

        openingOrder.sort(
                Comparator.<Place>comparingInt(p -> {

                    int availability =
                            availableDays.getOrDefault(
                                    p.getPlaceId(), 0
                            );

                    return availability == 0
                            ? Integer.MAX_VALUE
                            : availability;

                }).thenComparingInt(p ->

                        origin == null
                                ? 0
                                : matrix.leg(origin, p).minutes()
                )
        );

        Attempt best = buildAttempt(
                plan,
                geographicOrder,
                dayCount,
                matrix,
                hoursCache,
                costCache,
                origin
        );

        Attempt alternative = buildAttempt(
                plan,
                openingOrder,
                dayCount,
                matrix,
                hoursCache,
                costCache,
                origin
        );

        if (betterAttempt(
                alternative,
                best,
                matrix,
                origin
        )) {
            best = alternative;
        }

        // BƯỚC 3: Cải thiện phân bổ giữa các ngày.

        improveAssignment(
                plan,
                best,
                matrix,
                hoursCache,
                costCache,
                origin
        );

// Tối ưu thứ tự các ngày dựa trên GPS
// và điểm kết thúc của ngày trước.
        prioritizeDayOrder(
                plan,
                best,
                matrix,
                hoursCache,
                costCache,
                origin
        );

        List<List<Visit>> result = new ArrayList<>();

        for (DayRoute route : best.routes()) {
            result.add(new ArrayList<>(route.visits()));
        }

        // BƯỚC 4: Các địa điểm chưa có khung giờ phù hợp
        // vẫn được đưa vào lịch trình và gắn cảnh báo.

        for (Place place : best.remaining()) {

            int targetDay = nearestDay(
                    place,
                    result,
                    matrix
            );

            List<Visit> day = result.get(targetDay);

            int travel = 0;
            Long travelDistanceMeters = 0L;

            if (!day.isEmpty()) {

                Place previous = day.get(day.size() - 1).place();

                TravelDistanceMatrixService.Leg leg =
                        matrix.leg(previous, place);

                travel = leg.minutes();

                travelDistanceMeters = leg.distanceMeters();
            }

            String note =
                    "[Cảnh báo lịch trình] Chưa tìm được khung giờ "
                            + "phù hợp với giờ mở cửa hoặc thời gian di chuyển. "
                            + "Địa điểm vẫn được giữ lại. "
                            + "Vui lòng điều chỉnh thời gian.";

            day.add(
                    new Visit(
                            place,
                            null,
                            null,
                            travel,
                            costCache.get(place.getPlaceId()),
                            note,
                            travelDistanceMeters
                    )
            );
        }

        // BƯỚC 5: Tổng hợp cảnh báo.

        for (int d = 0; d < result.size(); d++) {

            List<Visit> day = result.get(d);

            for (String warning : dayWarnings(day, plan)) {

                warnings.add(
                        "Ngày " + (d + 1) + ": " + warning
                );
            }

            for (Visit visit : day) {

                if (visit.note() != null) {

                    warnings.add(
                            "Ngày " + (d + 1)
                                    + " - " + visit.place().getName()
                                    + ": " + visit.note()
                    );
                }
            }
        }

        BigDecimal totalCost = result.stream()
                .flatMap(Collection::stream)
                .map(Visit::estimatedCost)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        if (plan.getBudget() != null
                && totalCost.compareTo(plan.getBudget()) > 0) {

            BigDecimal excess = totalCost.subtract(
                    plan.getBudget()
            );

            warnings.add(
                    "Lịch trình vượt ngân sách dự kiến "
                            + excess.toPlainString()
                            + " " + plan.getCurrency()
                            + ". Bạn vẫn có thể sử dụng "
                            + "hoặc điều chỉnh lịch trình."
            );
        }

        return new Schedule(
                result,
                List.copyOf(warnings)
        );
    }

    // =====================================================
    // PHÂN CỤM ĐỊA ĐIỂM
    // =====================================================

    private List<Place> geographicOrder(
            List<Place> places,
            TravelDistanceMatrixService.Matrix matrix,
            Map<Long, Integer> availableDays
    ) {

        List<Place> remaining = new ArrayList<>(places);
        List<Place> ordered = new ArrayList<>();

        while (!remaining.isEmpty()) {

            Place best = null;
            int bestAvailability = Integer.MAX_VALUE;
            int bestDistance = -1;

            for (Place candidate : remaining) {

                int availability = availableDays.getOrDefault(
                        candidate.getPlaceId(), 0
                );

                // Địa điểm không có giờ phù hợp
                // được xử lý ở bước fallback.

                if (availability == 0) {
                    availability = Integer.MAX_VALUE;
                }

                int separation = 0;

                if (!ordered.isEmpty()) {

                    separation = ordered.stream()
                            .mapToInt(p ->
                                    matrix.separation(p, candidate)
                            )
                            .min()
                            .orElse(0);
                }

                if (best == null
                        || availability < bestAvailability
                        || (availability == bestAvailability
                        && separation > bestDistance)) {

                    best = candidate;
                    bestAvailability = availability;
                    bestDistance = separation;
                }
            }

            ordered.add(best);
            remaining.remove(best);
        }

        return ordered;
    }

    // =====================================================
    // PHÂN BỔ ĐỊA ĐIỂM VÀO TỪNG NGÀY
    // =====================================================


    private double tripScore(
            List<DayRoute> routes,
            TravelDistanceMatrixService.Matrix matrix,
            Place origin
    ) {

        double score = 0;

        Place previous = origin;

        boolean firstDay = true;

        for (DayRoute route : routes) {

            score += route.score();

            if (route.visits().isEmpty()) {
                continue;
            }

            Place first = route.visits()
                    .get(0)
                    .place();

            if (previous != null) {

                TravelDistanceMatrixService.Leg leg =
                        matrix.leg(previous, first);

                double travelScore = leg.minutes();

                if (leg.meters() >= 0) {
                    travelScore += leg.meters() / 1000.0;
                }

                // Ưu tiên mạnh chặng từ GPS
                // đến địa điểm đầu tiên của chuyến đi.
                double weight =
                        firstDay && origin != null
                                ? 3.0
                                : 1.0;

                score += travelScore * weight;
            }

            previous = route.visits()
                    .get(route.visits().size() - 1)
                    .place();

            firstDay = false;
        }

        return score;
    }
    private Place createOrigin(
            Double latitude,
            Double longitude
    ) {

        if (latitude == null
                || longitude == null
                || !Double.isFinite(latitude)
                || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90
                || Math.abs(longitude) > 180) {

            return null;
        }

        Place origin = new Place();

        origin.setPlaceId(Long.MIN_VALUE);
        origin.setName("Điểm xuất phát");
        origin.setLatitude(latitude);
        origin.setLongitude(longitude);

        return origin;
    }
    private Attempt buildAttempt(
            TravelPlan plan,
            List<Place> ordered,
            int dayCount,
            TravelDistanceMatrixService.Matrix matrix,
            Map<Long, List<PlaceOpeningHour>> hoursCache,
            Map<Long, BigDecimal> costCache,
            Place origin
    ) {

        List<List<Place>> assigned = new ArrayList<>();
        List<DayRoute> routes = new ArrayList<>();
        List<Place> remaining = new ArrayList<>();

        for (int d = 0; d < dayCount; d++) {

            assigned.add(new ArrayList<>());

            routes.add(
                    new DayRoute(new ArrayList<>(), 0)
            );
        }

        for (Place place : ordered) {

            Insertion best = null;

            for (int d = 0; d < dayCount; d++) {

                List<Place> current = assigned.get(d);

                // Thử chèn địa điểm vào mọi vị trí
                // trong từng ngày.

                for (int position = 0;
                     position <= current.size();
                     position++) {

                    List<Place> candidate =
                            new ArrayList<>(current);

                    candidate.add(position, place);

                    DayRoute route = scheduleDay(
                            candidate,
                            plan.getStartDate().plusDays(d),
                            plan,
                            matrix,
                            hoursCache,
                            costCache
                    );

                    if (route == null) {
                        continue;
                    }

                    List<DayRoute> candidateRoutes =
                            new ArrayList<>(routes);

                    candidateRoutes.set(d, route);

                    double increase =
                            tripScore(candidateRoutes, matrix, origin)
                                    - tripScore(routes, matrix, origin);

                    if (best == null
                            || increase < best.score()) {

                        best = new Insertion(
                                d,
                                candidate,
                                route,
                                increase
                        );
                    }
                }
            }

            if (best != null) {

                assigned.set(
                        best.dayIndex(),
                        best.places()
                );

                routes.set(
                        best.dayIndex(),
                        best.route()
                );

            } else {

                // Không loại bỏ địa điểm.

                remaining.add(place);
            }
        }

        return new Attempt(assigned, routes, remaining);
    }

    private boolean betterAttempt(
            Attempt candidate,
            Attempt current,
            TravelDistanceMatrixService.Matrix matrix,
            Place origin
    ) {

        // Luôn ưu tiên phương án bố trí được
        // nhiều địa điểm có giờ hợp lệ hơn.

        if (candidate.remaining().size()
                != current.remaining().size()) {

            return candidate.remaining().size()
                    < current.remaining().size();
        }

        double candidateScore = tripScore(
                candidate.routes(),
                matrix,
                origin
        );

        double currentScore = tripScore(
                current.routes(),
                matrix,
                origin
        );

        return candidateScore < currentScore;
    }

    // =====================================================
    // TỐI ƯU PHÂN BỔ GIỮA CÁC NGÀY
    // =====================================================

    private void improveAssignment(
            TravelPlan plan,
            Attempt attempt,
            TravelDistanceMatrixService.Matrix matrix,
            Map<Long, List<PlaceOpeningHour>> hoursCache,
            Map<Long, BigDecimal> costCache,
            Place origin
    ) {

        List<List<Place>> assigned = attempt.assigned();
        List<DayRoute> routes = attempt.routes();

        // Giới hạn số vòng để tránh chạy quá lâu.

        for (int round = 0; round < 3; round++) {

            boolean improved = false;

            for (int from = 0;
                 from < assigned.size();
                 from++) {

                List<Place> source = assigned.get(from);

                if (source.isEmpty()) {
                    continue;
                }

                for (int i = 0; i < source.size(); i++) {

                    Place moving = source.get(i);

                    List<Place> newSource =
                            new ArrayList<>(source);

                    newSource.remove(i);

                    DayRoute sourceRoute = scheduleDay(
                            newSource,
                            plan.getStartDate().plusDays(from),
                            plan,
                            matrix,
                            hoursCache,
                            costCache
                    );

                    if (sourceRoute == null) {
                        continue;
                    }

                    for (int to = 0;
                         to < assigned.size();
                         to++) {

                        if (from == to) {
                            continue;
                        }

                        List<Place> target = assigned.get(to);

                        for (int pos = 0;
                             pos <= target.size();
                             pos++) {

                            List<Place> newTarget =
                                    new ArrayList<>(target);

                            newTarget.add(pos, moving);

                            DayRoute targetRoute = scheduleDay(
                                    newTarget,
                                    plan.getStartDate().plusDays(to),
                                    plan,
                                    matrix,
                                    hoursCache,
                                    costCache
                            );

                            if (targetRoute == null) {
                                continue;
                            }

                            double oldScore = tripScore(
                                    routes,
                                    matrix,
                                    origin
                            );

                            List<DayRoute> candidateRoutes =
                                    new ArrayList<>(routes);

                            candidateRoutes.set(from, sourceRoute);
                            candidateRoutes.set(to, targetRoute);

                            double newScore = tripScore(
                                    candidateRoutes,
                                    matrix,
                                    origin
                            );

                            if (newScore + 0.01 < oldScore) {

                                assigned.set(from, newSource);
                                assigned.set(to, newTarget);

                                routes.set(from, sourceRoute);
                                routes.set(to, targetRoute);

                                improved = true;
                                break;
                            }
                        }

                        if (improved) {
                            break;
                        }
                    }

                    if (improved) {
                        break;
                    }
                }

                if (improved) {
                    break;
                }
            }

            if (!improved) {
                break;
            }
        }
    }

    // =====================================================
    // SẮP XẾP LỊCH TRÌNH TRONG MỘT NGÀY
    // =====================================================


    private void prioritizeDayOrder(
            TravelPlan plan,
            Attempt attempt,
            TravelDistanceMatrixService.Matrix matrix,
            Map<Long, List<PlaceOpeningHour>> hoursCache,
            Map<Long, BigDecimal> costCache,
            Place origin
    ) {

        // Không có GPS thì giữ nguyên kết quả cũ.
        if (origin == null) {
            return;
        }

        List<List<Place>> assigned = attempt.assigned();

        List<DayRoute> routes = attempt.routes();

        Place previous = origin;

        for (int d = 0; d < routes.size(); d++) {

            int bestIndex = d;

            DayRoute bestCurrentRoute = routes.get(d);

            DayRoute bestOtherRoute = null;

            int bestTravelMinutes =
                    Integer.MAX_VALUE;

            double bestScore =
                    tripScore(routes, matrix, origin);

            // Khoảng cách từ điểm neo đến ngày hiện tại.
            if (!routes.get(d).visits().isEmpty()) {

                Place first = routes.get(d)
                        .visits()
                        .get(0)
                        .place();

                bestTravelMinutes =
                        matrix.leg(previous, first)
                                .minutes();
            }

            // Thử các nhóm địa điểm của những ngày sau.
            for (int next = d + 1;
                 next < routes.size();
                 next++) {

                if (assigned.get(next).isEmpty()) {
                    continue;
                }

                // Thử đưa toàn bộ nhóm ngày next
                // về ngày d.
                DayRoute candidateCurrent =
                        scheduleDay(
                                assigned.get(next),
                                plan.getStartDate().plusDays(d),
                                plan,
                                matrix,
                                hoursCache,
                                costCache
                        );

                if (candidateCurrent == null
                        || candidateCurrent.visits().isEmpty()) {
                    continue;
                }

                // Thử đưa nhóm ngày d sang ngày next.
                DayRoute candidateOther =
                        scheduleDay(
                                assigned.get(d),
                                plan.getStartDate().plusDays(next),
                                plan,
                                matrix,
                                hoursCache,
                                costCache
                        );

                if (candidateOther == null) {
                    continue;
                }

                Place candidateFirst =
                        candidateCurrent.visits()
                                .get(0)
                                .place();

                int travelMinutes =
                        matrix.leg(previous, candidateFirst)
                                .minutes();

                List<DayRoute> candidateRoutes =
                        new ArrayList<>(routes);

                candidateRoutes.set(d, candidateCurrent);

                candidateRoutes.set(next, candidateOther);

                double candidateScore =
                        tripScore(
                                candidateRoutes,
                                matrix,
                                origin
                        );

                // Ưu tiên nhóm gần điểm neo hơn.
                // Nếu thời gian bằng nhau thì chọn
                // phương án có tổng điểm thấp hơn.
                boolean better =
                        travelMinutes < bestTravelMinutes
                                || (
                                travelMinutes == bestTravelMinutes
                                        && candidateScore < bestScore
                        );

                if (better) {

                    bestIndex = next;

                    bestTravelMinutes = travelMinutes;

                    bestScore = candidateScore;

                    bestCurrentRoute = candidateCurrent;

                    bestOtherRoute = candidateOther;
                }
            }

            // Hoán đổi toàn bộ nhóm của hai ngày.
            if (bestIndex != d) {

                Collections.swap(
                        assigned,
                        d,
                        bestIndex
                );

                routes.set(d, bestCurrentRoute);

                routes.set(bestIndex, bestOtherRoute);
            }

            // Điểm cuối ngày hiện tại trở thành
            // điểm xuất phát để xét ngày tiếp theo.
            if (!routes.get(d).visits().isEmpty()) {

                List<Visit> visits =
                        routes.get(d).visits();

                previous = visits
                        .get(visits.size() - 1)
                        .place();
            }
        }
    }
    private DayRoute scheduleDay(
            List<Place> places,
            LocalDate date,
            TravelPlan plan,
            TravelDistanceMatrixService.Matrix matrix,
            Map<Long, List<PlaceOpeningHour>> hoursCache,
            Map<Long, BigDecimal> costCache
    ) {

        List<Visit> visits = new ArrayList<>();

        Place previous = null;

        int cursor = DAY_START;

        double score = 0;
        long totalTravel = 0;

        for (Place place : places) {

            if (!"ACTIVE".equals(place.getStatus())) {
                return null;
            }

            TravelDistanceMatrixService.Leg leg =
                    previous == null
                            ? new TravelDistanceMatrixService.Leg(
                            0, 0, false
                    )
                            : matrix.leg(previous, place);

            int travel = leg.minutes();

            totalTravel += travel;

            long arrival = (long) cursor + travel;

            if (arrival >= DAY_END) {
                return null;
            }

            int duration = visitDurationMinutes(place);

            OpeningWindow opening = openingWindow(
                    place,
                    date,
                    hoursCache
            );

            if (opening == null) {
                return null;
            }

            int start = Math.max(
                    (int) arrival,
                    opening.from()
            );

            // Ưu tiên các khung giờ ăn uống.

            if (isFood(place)) {

                start = preferredMealStart(
                        start,
                        duration,
                        opening.to()
                );
            }

            int end = start + duration;

            if (end > opening.to() || end > DAY_END) {
                return null;
            }

            List<String> notes = new ArrayList<>();

            if (travel > TravelDistanceMatrixService.FAR_MINUTES) {

                notes.add(
                        "Chặng di chuyển dài, khoảng "
                                + travel + " phút."
                );

                score += (travel - 60) * 3.0;
            }

            if (leg.estimated()) {

                notes.add(
                        "Thời gian di chuyển chỉ là ước lượng, "
                                + "chưa có dữ liệu tuyến đường phù hợp."
                );
            }

            if (isFood(place) && !isMealTime(start)) {

                notes.add(
                        "Địa điểm ăn uống nằm ngoài khung giờ "
                                + "ăn được đề xuất."
                );

                score += 45;
            }

            // Cộng chi phí chờ mở cửa.

            score += (start - arrival) * 0.25;

            // Chi phí di chuyển là yếu tố chính.

            score += travel;

            if (leg.meters() >= 0) {
                score += leg.meters() / 1000.0;
            }

            visits.add(
                    new Visit(
                            place,
                            toTime(start),
                            toTime(end),
                            travel,
                            costCache.get(place.getPlaceId()),
                            notes.isEmpty()
                                    ? null
                                    : "[Cảnh báo lịch trình] "
                                    + String.join(" ", notes),

                            leg.distanceMeters()
                    )
            );

            cursor = end + REST_MINUTES;
            previous = place;
        }

        // Phạt nếu các địa điểm trong cùng ngày
        // phân bố quá xa nhau.

        int diameter = 0;

        for (int i = 0; i < places.size(); i++) {

            for (int j = i + 1;
                 j < places.size();
                 j++) {

                diameter = Math.max(
                        diameter,
                        matrix.separation(
                                places.get(i),
                                places.get(j)
                        )
                );
            }
        }

        score += Math.max(0, diameter - 40) * 4.0;

        // Phạt nếu tổng thời gian di chuyển quá nhiều.

        score += Math.max(
                0,
                totalTravel
                        - TravelDistanceMatrixService.DAILY_TRAVEL_WARNING
        ) * 2.0;

        // Chỉ cân bằng số hoạt động nhẹ nhàng.
        // Không để tiêu chí này lấn át khoảng cách.

        score += places.size() * (double) places.size() * 4;

        int excess = Math.max(
                0,
                places.size() - preferredDailyCount(plan)
        );

        score += excess * (double) excess * 15;

        return new DayRoute(visits, score);
    }

    // =====================================================
    // BUSINESS RULES - KHUNG GIỜ ĂN UỐNG
    // =====================================================

    private int preferredMealStart(
            int earliest,
            int duration,
            int closing
    ) {

        int[][] mealWindows = {
                {8 * 60, 9 * 60 + 30},
                {11 * 60, 13 * 60 + 30},
                {17 * 60 + 30, 19 * 60}
        };

        for (int[] window : mealWindows) {

            int candidate = Math.max(
                    earliest,
                    window[0]
            );

            if (candidate <= window[1]
                    && candidate + duration <= closing
                    && candidate + duration <= DAY_END
                    && candidate - earliest <= 60) {

                return candidate;
            }
        }

        // Không thể vào giờ ăn ưu tiên:
        // vẫn xếp, sau đó đưa ra cảnh báo.

        return earliest;
    }

    private boolean isMealTime(int minutes) {

        return (minutes >= 8 * 60
                && minutes <= 9 * 60 + 30)

                || (minutes >= 11 * 60
                && minutes <= 13 * 60 + 30)

                || (minutes >= 17 * 60 + 30
                && minutes <= 19 * 60);
    }

    private String categoryGroup(Place place) {

        PlaceCategory category = place.getCategory();

        if (category == null) {
            return "";
        }

        if (category.getParent() != null) {
            category = category.getParent();
        }

        return Objects.toString(
                category.getCode(), ""
        ).toLowerCase(Locale.ROOT);
    }

    private boolean isFood(Place place) {

        String group = categoryGroup(place);

        return group.contains("fnb")
                || group.contains("food")
                || group.contains("restaurant");
    }

    private int visitDurationMinutes(Place place) {

        String group = categoryGroup(place);

        String code = place.getCategory() == null
                ? ""
                : Objects.toString(
                place.getCategory().getCode(), ""
        ).toLowerCase(Locale.ROOT);

        if (code.contains("cafe")
                || code.contains("coffee")) {

            return 45;
        }

        if (isFood(place)) {
            return 75;
        }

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

    private OpeningWindow openingWindow(
            Place place,
            LocalDate date,
            Map<Long, List<PlaceOpeningHour>> hoursCache
    ) {

        List<PlaceOpeningHour> hours =
                hoursCache.getOrDefault(
                        place.getPlaceId(),
                        List.of()
                );

        // Chưa có giờ mở cửa:
        // sử dụng khung giờ mặc định.

        if (hours.isEmpty()) {
            return new OpeningWindow(DAY_START, DAY_END);
        }

        PlaceOpeningHour opening = hours.stream()
                .filter(h ->
                        h.getDayOfWeek() != null
                                && h.getDayOfWeek()
                                == date.getDayOfWeek().getValue()
                )
                .findFirst()
                .orElse(null);

        if (opening == null
                || Boolean.TRUE.equals(opening.getIsClosed())) {

            return null;
        }

        int from = opening.getOpenTime() == null
                ? DAY_START
                : toMinutes(opening.getOpenTime());

        int to = opening.getCloseTime() == null
                ? DAY_END
                : toMinutes(opening.getCloseTime());

        if (to < from) {
            to = 24 * 60;
        }

        from = Math.max(from, DAY_START);
        to = Math.min(to, DAY_END);

        return to <= from
                ? null
                : new OpeningWindow(from, to);
    }

    // =====================================================
    // PHÂN BỔ ĐỊA ĐIỂM CHƯA XẾP ĐƯỢC
    // =====================================================

    private int nearestDay(
            Place place,
            List<List<Visit>> days,
            TravelDistanceMatrixService.Matrix matrix
    ) {

        int bestDay = 0;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int d = 0; d < days.size(); d++) {

            List<Visit> day = days.get(d);

            int maxSeparation = 0;

            for (Visit visit : day) {

                maxSeparation = Math.max(
                        maxSeparation,
                        matrix.separation(
                                visit.place(),
                                place
                        )
                );
            }

            double score = maxSeparation
                    + day.size() * 5.0;

            if (score < bestScore) {

                bestScore = score;
                bestDay = d;
            }
        }

        return bestDay;
    }

    // =====================================================
    // CẢNH BÁO THEO NGÀY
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

        long travel = visits.stream()
                .mapToLong(Visit::travelMinutes)
                .sum();

        if (travel > TravelDistanceMatrixService
                .DAILY_TRAVEL_WARNING) {

            warnings.add(
                    "Tổng thời gian di chuyển dự kiến "
                            + travel + " phút. "
                            + "Nên chuyển bớt các địa điểm xa "
                            + "sang ngày khác."
            );
        }

        int recommended = preferredDailyCount(plan);

        if (visits.size() > recommended) {

            warnings.add(
                    "Có " + visits.size()
                            + " hoạt động, nhiều hơn nhịp độ đã chọn ("
                            + recommended + " hoạt động/ngày)."
            );
        }

        long pending = visits.stream()
                .filter(v -> v.start() == null
                        || v.end() == null)
                .count();

        if (pending > 0) {

            warnings.add(
                    pending + " địa điểm chưa có khung giờ "
                            + "phù hợp. Vui lòng điều chỉnh."
            );
        }

        return warnings;
    }

    private int preferredDailyCount(TravelPlan plan) {

        String pace = plan.getTravelPace() == null
                ? "BALANCED"
                : plan.getTravelPace();

        return switch (pace) {
            case "RELAXED" -> 3;
            case "PACKED" -> 6;
            default -> 4;
        };
    }

    // =====================================================
    // TÍNH CHI PHÍ THAM KHẢO
    // =====================================================

    private BigDecimal referenceCost(
            Long placeId,
            TravelPlan plan
    ) {

        List<PlacePrice> rows =
                prices.findByPlacePlaceIdOrderByPriceIdAsc(
                        placeId
                );

        PlacePrice cheapest = rows.stream()
                .filter(p -> p.getAmount() != null)
                .filter(p ->
                        Objects.equals(
                                p.getCurrency(),
                                plan.getCurrency() == null
                                        ? "VND"
                                        : plan.getCurrency()
                        )
                )
                .min(
                        Comparator.comparing(
                                PlacePrice::getAmount
                        )
                )
                .orElse(null);

        if (cheapest == null) {
            return null;
        }

        String priceType = Objects.toString(
                cheapest.getPriceType(), ""
        ).toUpperCase(Locale.ROOT);

        boolean perPerson =
                priceType.contains("TICKET")
                        || priceType.contains("MEAL")
                        || priceType.contains("PERSON");

        int groupSize = plan.getGroupSize() == null
                ? 1
                : plan.getGroupSize();

        return perPerson
                ? cheapest.getAmount().multiply(
                BigDecimal.valueOf(groupSize)
        )
                : cheapest.getAmount();
    }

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