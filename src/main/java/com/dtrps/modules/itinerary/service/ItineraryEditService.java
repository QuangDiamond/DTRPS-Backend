package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.itinerary.service.ItinerarySchedulingService.TimedPoint;
import com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.Leg;
import com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.Matrix;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.entity.PlacePrice;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.poi.repository.PlaceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.DAILY_TRAVEL_WARNING;
import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.FAR_MINUTES;

@Service
public class ItineraryEditService {

    private static final int REST_MINUTES = ItinerarySchedulingService.REST;
    private static final String MARK = "[Cảnh báo lịch trình]";
    private static final String CROSS = ItinerarySchedulingService.CROSS;
    private static final Set<String> LOCKED = Set.of("IN_PROGRESS", "COMPLETED");

    private final TravelPlanRepository plans;
    private final ItineraryRepository itineraries;
    private final ItineraryDayRepository days;
    private final ItineraryItemRepository items;
    private final TripProgressRepository progress;
    private final TripDayProgressRepository dayProgress;
    private final PlanPlaceRepository selected;
    private final PlaceRepository places;
    private final PlaceOpeningHourRepository hours;
    private final PlacePriceRepository prices;
    private final TravelDistanceMatrixService distanceMatrix;

    public ItineraryEditService(
            TravelPlanRepository plans,
            ItineraryRepository itineraries,
            ItineraryDayRepository days,
            ItineraryItemRepository items,
            TripProgressRepository progress,
            TripDayProgressRepository dayProgress,
            PlanPlaceRepository selected,
            PlaceRepository places,
            PlaceOpeningHourRepository hours,
            PlacePriceRepository prices,
            TravelDistanceMatrixService distanceMatrix
    ) {
        this.plans = plans;
        this.itineraries = itineraries;
        this.days = days;
        this.items = items;
        this.progress = progress;
        this.dayProgress = dayProgress;
        this.selected = selected;
        this.places = places;
        this.hours = hours;
        this.prices = prices;
        this.distanceMatrix = distanceMatrix;
    }

    public record EditRequest(
            Long itineraryId,
            Long itemId,
            Long placeId,
            LocalTime startTime,
            LocalTime endTime,
            Long swapWithItemId
    ) {}

    record DayRows(
            ItineraryDay day,
            List<ItineraryItem> rows,
            boolean locked
    ) {}

    record Route(Long from, Long to) {}

    @Transactional
    public void edit(
            Long userId,
            Long planId,
            EditRequest request
    ) {
        if (request == null
                || request.itineraryId() == null
                || request.itemId() == null) {

            throw invalid("Thiếu mã lịch trình hoặc hoạt động.");
        }

        TravelPlan plan = plans.lockById(planId)
                .orElseThrow(this::notFound);

        if (!Objects.equals(plan.getUser().getUserId(), userId)) {
            throw notFound();
        }

        if (finished(plan.getStatus()) || progress
                .findByItineraryPlanPlanIdOrderByProgressIdAsc(planId)
                .stream()
                .anyMatch(p ->
                        p.getCompletedAt() != null
                                || finished(p.getStatus())
                )) {

            throw conflict(
                    "Không thể sửa chuyến đi đã hoàn thành hoặc đã hủy."
            );
        }

        Itinerary active = itineraries
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        planId,
                        "ACTIVE"
                )
                .orElseThrow(this::notFound);

        if (!Objects.equals(
                active.getItineraryId(),
                request.itineraryId()
        )) {
            throw conflict(
                    "Lịch trình đã đổi phiên bản. Vui lòng tải lại."
            );
        }

        List<DayRows> trip = loadDays(active.getItineraryId());

        Map<Long, ItineraryItem> byId = new HashMap<>();

        for (DayRows day : trip) {
            for (ItineraryItem row : day.rows()) {
                byId.put(row.getItemId(), row);
            }
        }

        ItineraryItem first = byId.get(request.itemId());

        requireEditable(first, trip);

        Set<Long> changed = new HashSet<>();

        changed.add(first.getDay().getDayId());

        Map<Long, Route> before = previousRoutes(trip);

        if (request.swapWithItemId() != null) {

            if (request.placeId() != null
                    || request.startTime() != null
                    || request.endTime() != null) {

                throw invalid(
                        "Hoán đổi không được kèm thay đổi giờ hoặc địa điểm."
                );
            }

            if (request.itemId().equals(request.swapWithItemId())) {
                throw invalid("Hãy chọn hoạt động khác.");
            }

            ItineraryItem second = byId.get(
                    request.swapWithItemId()
            );

            requireEditable(second, trip);

            requireDestination(first.getPlace(), plan);

            requireDestination(second.getPlace(), plan);

            changed.add(second.getDay().getDayId());

            swap(first, second);

        } else {

            if (request.startTime() == null
                    || request.endTime() == null
                    || !request.endTime().isAfter(request.startTime())) {

                throw invalid(
                        "Hãy nhập đủ giờ. Giờ kết thúc phải sau giờ bắt đầu."
                );
            }

            if (request.placeId() != null
                    && !request.placeId().equals(
                    first.getPlace().getPlaceId()
            )) {

                replace(
                        plan,
                        first,
                        request.placeId(),
                        byId.values()
                );
            }

            first.setStartTime(request.startTime());

            first.setEndTime(request.endTime());
        }

        refresh(
                plan,
                trip,
                changed,
                before,
                true
        );
    }

    private static boolean finished(String status) {
        return "COMPLETED".equals(status)
                || "CANCELLED".equals(status);
    }

    // Luôn khóa kế hoạch trước, sau đó khóa các ngày theo thứ tự tăng dần.
    List<DayRows> loadDays(Long itineraryId) {
        List<DayRows> trip = new ArrayList<>();

        for (var ref : days
                .findByItineraryItineraryIdOrderByDayNumberAsc(
                        itineraryId
                )) {

            Long id = ref.getDayId();

            var day = days.lockByDayId(id)
                    .orElseThrow(this::notFound);

            boolean locked =
                    dayProgress.existsByDayDayIdAndStatusIn(
                            id,
                            LOCKED
                    );

            var rows = new ArrayList<>(
                    items.findOrderedByDayId(id)
            );

            rows.sort(
                    Comparator.comparing(
                            ItineraryItem::getItemOrder,
                            Comparator.nullsLast(
                                    Comparator.naturalOrder()
                            )
                    )
            );

            trip.add(new DayRows(day, rows, locked));
        }

        return trip;
    }

    private void requireEditable(
            ItineraryItem item,
            List<DayRows> trip
    ) {
        if (item == null) {
            throw notFound();
        }

        if (!"PLANNED".equals(item.getStatus())
                || items.countActivityProgressForItem(
                item.getItemId()
        ) > 0) {

            throw conflict(
                    "Hoạt động đã có tiến độ hoặc không ở trạng thái PLANNED."
            );
        }

        if (trip.stream().anyMatch(
                d -> d.locked()
                        && d.day().getDayId().equals(
                        item.getDay().getDayId()
                )
        )) {

            throw conflict(
                    "Chỉ được chỉnh sửa các ngày chưa bắt đầu."
            );
        }
    }

    private void requireDestination(
            Place place,
            TravelPlan plan
    ) {
        if (!"ACTIVE".equals(place.getStatus())) {
            throw invalid("Địa điểm chưa hoạt động.");
        }

        if (!plan.includesProvince(place.getProvince())) {
            throw invalid(
                    "Địa điểm phải thuộc tỉnh/thành của chuyến đi."
            );
        }
    }

    // Giữ ngày và khung giờ của từng ô.
    // Chi phí và ghi chú đi theo địa điểm.
    private void swap(
            ItineraryItem a,
            ItineraryItem b
    ) {
        Place place = a.getPlace();

        BigDecimal cost = a.getEstimatedCost();

        String notes = a.getNotes();

        a.setPlace(b.getPlace());
        a.setEstimatedCost(b.getEstimatedCost());
        a.setNotes(b.getNotes());

        b.setPlace(place);
        b.setEstimatedCost(cost);
        b.setNotes(notes);

        a.setWeatherNotifiedDate(null);
        b.setWeatherNotifiedDate(null);
    }

    private void replace(
            TravelPlan plan,
            ItineraryItem item,
            Long placeId,
            Collection<ItineraryItem> all
    ) {
        Place place = places.findById(placeId)
                .orElseThrow(this::notFound);

        requireDestination(place, plan);

        if (hasVisit(all, placeId)) {
            throw conflict(
                    "Địa điểm này đã có trong lịch trình. "
                            + "Hãy dùng chức năng hoán đổi."
            );
        }

        Long oldId = item.getPlace().getPlaceId();

        item.setPlace(place);

        item.setEstimatedCost(
                referenceCost(place, plan)
        );

        item.setWeatherNotifiedDate(null);

        syncSelection(
                plan,
                oldId,
                place,
                all
        );
    }

    private static boolean hasVisit(
            Collection<ItineraryItem> all,
            Long placeId
    ) {
        return all.stream().anyMatch(
                i -> !"CANCELLED".equals(i.getStatus())
                        && placeId.equals(i.getPlace().getPlaceId())
        );
    }

    // Dùng chung với ItineraryItemService trong cùng giao dịch
    // đã khóa TravelPlan.
    void syncSelection(
            TravelPlan plan,
            Long oldId,
            Place added,
            Collection<ItineraryItem> all
    ) {
        Long planId = plan.getPlanId();

        // Chỉ bỏ điểm cũ khi không còn lượt ghé nào.
        if (oldId != null && !hasVisit(all, oldId)) {

            selected.findByPlanPlanIdAndPlacePlaceId(
                    planId,
                    oldId
            ).ifPresent(selected::delete);
        }

        // Giữ nguyên độ ưu tiên nếu người dùng đã chọn địa điểm này.
        if (added != null
                && !selected.existsByPlanPlanIdAndPlacePlaceId(
                planId,
                added.getPlaceId()
        )) {

            PlanPlace row = new PlanPlace();

            row.setPlan(plan);
            row.setPlace(added);
            row.setPriority(0);
            row.setSource("USER");

            selected.save(row);
        }
    }

    private static boolean timed(ItineraryItem item) {
        return item.getStartTime() != null
                && item.getEndTime() != null;
    }

    private static Route route(
            ItineraryItem from,
            ItineraryItem to
    ) {
        return new Route(
                from == null
                        ? null
                        : from.getPlace().getPlaceId(),
                to.getPlace().getPlaceId()
        );
    }

    Map<Long, Route> previousRoutes(List<DayRows> trip) {
        Map<Long, Route> result = new HashMap<>();

        for (DayRows day : trip) {

            ItineraryItem previous = null;

            for (var item : day.rows()) {

                if (!"PLANNED".equals(item.getStatus())
                        || !timed(item)) {
                    continue;
                }

                result.put(
                        item.getItemId(),
                        route(previous, item)
                );

                previous = item;
            }
        }

        return result;
    }

    void refresh(
            TravelPlan plan,
            List<DayRows> trip,
            Set<Long> changed,
            Map<Long, Route> before,
            boolean sortByTime
    ) {
        List<DayRows> routes = new ArrayList<>();

        List<Place> points = new ArrayList<>();

        for (DayRows day : trip) {

            boolean edited = changed.contains(
                    day.day().getDayId()
            );

            if (edited && day.locked()) {
                throw conflict(
                        "Ngày này đã bắt đầu hoặc hoàn thành."
                );
            }

            List<ItineraryItem> rows = new ArrayList<>();

            for (ItineraryItem item : day.rows()) {

                if (!"PLANNED".equals(item.getStatus())) {
                    continue;
                }

                rows.add(item);

                if (timed(item)) {
                    points.add(item.getPlace());
                }
            }

            if (edited && sortByTime) {
                sortRows(
                        rows,
                        day.rows()
                );
            }

            routes.add(
                    new DayRows(
                            day.day(),
                            rows,
                            day.locked()
                    )
            );
        }

        // Dùng một ma trận cho cả chuyến.
        // Chỉ tính lại chi tiết các ngày vừa sửa.
        Matrix matrix = distanceMatrix.build(
                plan,
                points
        );

        Map<Long, List<String>> local = new HashMap<>();

        for (DayRows day : routes) {

            if (changed.contains(day.day().getDayId())) {

                validateDay(
                        plan,
                        day,
                        matrix,
                        before,
                        local
                );
            }
        }

        // Cảnh báo đi qua cùng hai khu xa nhau
        // có thể thay đổi ở nhiều ngày.
        Map<Long, String> repeated = repeatedAreas(
                routes,
                matrix
        );

        for (DayRows day : routes) {

            if (day.locked()) {
                continue;
            }

            for (var item : day.rows()) {

                Long id = item.getItemId();

                updateNotes(
                        item,
                        local.get(id),
                        repeated.get(id)
                );
            }
        }

        items.flush();
    }

    private void sortRows(
            List<ItineraryItem> rows,
            List<ItineraryItem> all
    ) {
        var old = new ArrayList<>(rows);

        rows.sort(
                Comparator.comparing(
                        (ItineraryItem i) ->
                                timed(i)
                                        ? i.getStartTime()
                                        : null,
                        Comparator.nullsLast(
                                Comparator.naturalOrder()
                        )
                )
        );

        if (rows.equals(old)) {
            return;
        }

        int max = all.stream()
                .map(ItineraryItem::getItemOrder)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .max()
                .orElse(0);

        if ((long) max + rows.size() > Integer.MAX_VALUE) {
            throw conflict(
                    "Thứ tự hoạt động đã đạt giới hạn."
            );
        }

        // Đổi qua vị trí tạm để tránh trùng khóa
        // UNIQUE(day_id, item_order).
        List<Integer> slots = old.stream()
                .map(ItineraryItem::getItemOrder)
                .toList();

        for (int i = 0; i < rows.size(); i++) {
            rows.get(i).setItemOrder(
                    max + i + 1
            );
        }

        items.flush();

        // Giữ các vị trí của hoạt động ngoài trạng thái PLANNED.
        for (int i = 0; i < rows.size(); i++) {

            rows.get(i).setItemOrder(
                    slots.get(i) == null
                            ? i + 1
                            : slots.get(i)
            );
        }

        items.flush();
    }

    private void validateDay(
            TravelPlan plan,
            DayRows data,
            Matrix matrix,
            Map<Long, Route> before,
            Map<Long, List<String>> local
    ) {
        ItineraryDay day = data.day();

        LocalDate date = plan.getStartDate()
                .plusDays(day.getDayNumber() - 1L);

        ItineraryItem previous = null;

        LocalTime latestEnd = null;

        long total = 0;

        int pending = 0;

        boolean incomplete = false;

        for (ItineraryItem item : data.rows()) {

            List<String> alerts = new ArrayList<>();

            local.put(
                    item.getItemId(),
                    alerts
            );

            // Địa điểm chưa có khung giờ.
            if (!timed(item)) {

                item.setTravelTimeMinutes(null);

                item.setTravelDistanceMeters(null);

                item.setTransportMode(null);

                pending++;

                alerts.add(
                        "Hoạt động chưa có khung giờ phù hợp. "
                                + "Vui lòng điều chỉnh."
                );

                continue;
            }

            checkOpeningHours(
                    item,
                    date,
                    alerts
            );

            // Tính lại thời gian và khoảng cách di chuyển.
            Leg leg = previous == null
                    ? new Leg(0, 0, false)
                    : matrix.leg(
                    previous.getPlace(),
                    item.getPlace()
            );

            Integer minutes = leg.minutes();

            item.setTravelTimeMinutes(minutes);

            item.setTravelDistanceMeters(
                    leg.distanceMeters()
            );

            // Xóa phương tiện cũ khi chặng đường thay đổi.
            if (!Objects.equals(
                    before.get(item.getItemId()),
                    route(previous, item)
            )) {
                item.setTransportMode(null);
            }

            if (minutes == null) {

                incomplete = true;

                alerts.add(
                        "Thiếu tọa độ để tính thời gian di chuyển. "
                                + "Hãy kiểm tra lại chặng này."
                );

            } else {

                total += minutes;

                if (minutes > FAR_MINUTES) {

                    alerts.add(
                            "Chặng di chuyển dài, khoảng "
                                    + minutes
                                    + " phút."
                    );
                }

                if (leg.estimated()) {

                    alerts.add(
                            "Thời gian di chuyển chỉ là ước lượng."
                    );
                }
            }

            // Kiểm tra trùng giờ và thời gian nghỉ.
            if (previous != null) {

                long gap = ChronoUnit.MINUTES.between(
                        previous.getEndTime(),
                        item.getStartTime()
                );

                if (item.getStartTime().isBefore(latestEnd)) {

                    alerts.add(
                            "Hoạt động bị trùng thời gian với hoạt động trước."
                    );

                } else if (minutes != null && gap < minutes) {

                    alerts.add(
                            "Không đủ thời gian di chuyển. "
                                    + "Cần khoảng "
                                    + minutes
                                    + " phút."
                    );

                } else if (minutes != null
                        && gap - minutes < REST_MINUTES) {

                    alerts.add(
                            "Thời gian nghỉ giữa hai hoạt động ít hơn "
                                    + REST_MINUTES
                                    + " phút."
                    );
                }
            }

            if (latestEnd == null
                    || item.getEndTime().isAfter(latestEnd)) {

                latestEnd = item.getEndTime();
            }

            previous = item;
        }

        // Tổng hợp cảnh báo của ngày.
        List<String> daily = new ArrayList<>();

        if (data.rows().isEmpty()) {

            daily.add(
                    "Ngày này chưa có địa điểm tham quan."
            );
        }

        if (total > DAILY_TRAVEL_WARNING) {

            String label = incomplete
                    ? "Thời gian di chuyển dự kiến ít nhất "
                    : "Tổng thời gian di chuyển dự kiến ";

            daily.add(
                    label
                            + total
                            + " phút. Các địa điểm có thể ở xa nhau."
            );
        }

        if (data.rows().size()
                > ItinerarySchedulingService.preferredDailyCount(plan)) {

            daily.add(
                    "Số lượng hoạt động vượt quá nhịp độ du lịch đã chọn."
            );
        }

        if (pending > 0) {

            daily.add(
                    pending
                            + " hoạt động chưa có khung giờ phù hợp."
            );
        }

        day.setNotes(
                daily.isEmpty()
                        ? null
                        : String.join("\n", daily)
        );
    }

    private void checkOpeningHours(
            ItineraryItem item,
            LocalDate date,
            List<String> alerts
    ) {
        var schedule = hours
                .findByPlacePlaceIdOrderByDayOfWeekAsc(
                        item.getPlace().getPlaceId()
                );

        if (schedule.isEmpty()) {

            alerts.add(
                    "Chưa có dữ liệu giờ mở cửa. Hãy kiểm tra trước khi đi."
            );

            return;
        }

        boolean openToday = false;

        for (PlaceOpeningHour h : schedule) {

            if (h.getDayOfWeek() == null
                    || h.getDayOfWeek()
                    != date.getDayOfWeek().getValue()
                    || Boolean.TRUE.equals(h.getIsClosed())) {

                continue;
            }

            openToday = true;

            LocalTime open = h.getOpenTime();

            LocalTime close = h.getCloseTime();

            boolean overnight =
                    open != null
                            && close != null
                            && close.isBefore(open);

            if ((open == null
                    || !item.getStartTime().isBefore(open))

                    && (close == null
                    || overnight
                    || !item.getEndTime().isAfter(close))) {

                return;
            }
        }

        alerts.add(
                openToday
                        ? "Khung giờ không phù hợp với giờ mở cửa."
                        : "Địa điểm có thể đóng cửa vào ngày này."
        );
    }

    // Cùng quy tắc gom khu với lúc tạo lịch.
    // Chỉ các điểm có giờ mới tạo thành chặng.
    private Map<Long, String> repeatedAreas(
            List<DayRows> trip,
            Matrix matrix
    ) {
        Map<Integer, List<ItineraryItem>> itemsByDay =
                new LinkedHashMap<>();

        Map<Integer, List<TimedPoint>> routes =
                new LinkedHashMap<>();

        for (DayRows day : trip) {

            int number = day.day().getDayNumber();

            var timed = day.rows()
                    .stream()
                    .filter(ItineraryEditService::timed)
                    .toList();

            itemsByDay.put(number, timed);

            List<TimedPoint> points = new ArrayList<>();

            for (int i = 0; i < timed.size(); i++) {

                ItineraryItem item = timed.get(i);

                Integer minutes = item.getTravelTimeMinutes();

                if (i > 0 && minutes == null) {

                    minutes = matrix.leg(
                            timed.get(i - 1).getPlace(),
                            item.getPlace()
                    ).minutes();
                }

                points.add(
                        new TimedPoint(
                                item.getPlace(),
                                minutes
                        )
                );
            }

            routes.put(number, points);
        }

        Map<Long, String> result = new HashMap<>();

        ItinerarySchedulingService
                .repeatedAreas(routes, matrix)
                .forEach((day, alerts) ->
                        alerts.forEach((index, message) ->
                                result.put(
                                        itemsByDay.get(day)
                                                .get(index)
                                                .getItemId(),
                                        message
                                )
                        )
                );

        return result;
    }

    private void updateNotes(
            ItineraryItem item,
            List<String> local,
            String repeated
    ) {
        String old = Objects.toString(
                item.getNotes(),
                ""
        );

        if (local == null
                && repeated == null
                && !old.contains(CROSS)) {

            return;
        }

        List<String> personal = new ArrayList<>();

        List<String> alerts = local == null
                ? new ArrayList<>()
                : new ArrayList<>(local);

        for (String line : old.lines().toList()) {

            if (!line.startsWith(MARK)) {

                personal.add(line);

            } else if (local == null) {

                // Ngày không sửa trực tiếp vẫn giữ
                // cảnh báo riêng của từng hoạt động.
                String previous = line.substring(
                        MARK.length()
                ).trim();

                int cut = previous.indexOf(CROSS);

                if (cut >= 0) {

                    previous = previous.substring(
                            0,
                            cut
                    ).trim();
                }

                if (!previous.isBlank()) {
                    alerts.add(previous);
                }
            }
        }

        if (repeated != null) {
            alerts.add(repeated);
        }

        if (!alerts.isEmpty()) {

            personal.add(
                    0,
                    MARK + " " + String.join(" ", alerts)
            );
        }

        String notes = String.join(
                "\n",
                personal
        );

        item.setNotes(
                notes.isBlank()
                        ? null
                        : notes
        );
    }

    private BigDecimal referenceCost(
            Place place,
            TravelPlan plan
    ) {
        String currency = Objects.toString(
                plan.getCurrency(),
                "VND"
        );

        PlacePrice fee = prices
                .findByPlacePlaceIdOrderByPriceIdAsc(
                        place.getPlaceId()
                )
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

        if (fee == null) {
            return null;
        }

        String type = Objects.toString(
                fee.getPriceType(),
                ""
        ).toUpperCase(Locale.ROOT);

        int size = plan.getGroupSize() == null
                ? 1
                : plan.getGroupSize();

        return type.contains("TICKET")
                || type.contains("MEAL")
                || type.contains("PERSON")

                ? fee.getAmount().multiply(
                BigDecimal.valueOf(size)
        )

                : fee.getAmount();
    }

    private ApiException notFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "Không tìm thấy lịch trình hoặc hoạt động."
        );
    }

    private ApiException invalid(String message) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                message
        );
    }

    private ApiException conflict(String message) {
        return new ApiException(
                HttpStatus.CONFLICT,
                message
        );
    }
}