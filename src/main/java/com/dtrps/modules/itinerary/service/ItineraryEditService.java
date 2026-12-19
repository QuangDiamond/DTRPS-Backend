package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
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

    // =====================================================
    // CẤU HÌNH KIỂM TRA LỊCH TRÌNH
    // =====================================================

    private static final int LOCAL_MINUTES = 30;

    private static final int REST_MINUTES = 15;

    private static final String MARK =
            "[Cảnh báo lịch trình]";

    private static final String CROSS =
            "Lịch có chặng dài giữa khu vực ";

    private static final Set<String> LOCKED =
            Set.of("IN_PROGRESS", "COMPLETED");

    // =====================================================
    // REPOSITORY VÀ SERVICE
    // =====================================================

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

    // =====================================================
    // DTO CHỈNH SỬA LỊCH TRÌNH
    // =====================================================

    public record EditRequest(
            Long itineraryId,
            Long itemId,
            Long placeId,
            LocalTime startTime,
            LocalTime endTime,
            Long swapWithItemId
    ) {}

    // =====================================================
    // DỮ LIỆU HỖ TRỢ KIỂM TRA LỊCH TRÌNH
    // =====================================================

    record DayRows(
            ItineraryDay day,
            List<ItineraryItem> rows,
            boolean locked
    ) {}

    record Route(
            Long from,
            Long to
    ) {}

    private record AreaPair(
            int low,
            int high
    ) {}

    private record Crossing(
            ItineraryItem from,
            ItineraryItem to
    ) {}

    // =====================================================
    // HÀM CHÍNH CHỈNH SỬA LỊCH TRÌNH
    // =====================================================

    @Transactional
    public void edit(
            Long userId,
            Long planId,
            EditRequest request
    ) {

        // BƯỚC 1. Kiểm tra dữ liệu đầu vào

        if (request == null
                || request.itineraryId() == null
                || request.itemId() == null) {

            throw invalid(
                    "Thiếu mã lịch trình hoặc hoạt động."
            );
        }

        // BƯỚC 2. Lấy và khóa kế hoạch du lịch

        TravelPlan plan = plans.lockById(planId)
                .orElseThrow(this::notFound);

        // Kiểm tra quyền sở hữu

        if (!Objects.equals(
                plan.getUser().getUserId(),
                userId
        )) {
            throw notFound();
        }

        // BƯỚC 3. Kiểm tra trạng thái chuyến đi

        if ("COMPLETED".equals(plan.getStatus())

                || "CANCELLED".equals(plan.getStatus())

                || progress
                .findByItineraryPlanPlanIdOrderByProgressIdAsc(planId)
                .stream()

                .anyMatch(p ->
                        p.getCompletedAt() != null

                                || "COMPLETED".equals(
                                p.getStatus()
                        )

                                || "CANCELLED".equals(
                                p.getStatus()
                        ))) {

            throw conflict(
                    "Không thể sửa chuyến đi đã hoàn thành hoặc đã hủy."
            );
        }

        // BƯỚC 4. Lấy phiên bản lịch trình ACTIVE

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

        // BƯỚC 5. Lấy toàn bộ ngày trong chuyến đi

        List<DayRows> trip = loadDays(
                active.getItineraryId()
        );

        Map<Long, ItineraryItem> byId =
                new HashMap<>();

        for (DayRows day : trip) {

            for (ItineraryItem row : day.rows()) {

                byId.put(
                        row.getItemId(),
                        row
                );
            }
        }

        // BƯỚC 6. Tìm hoạt động cần chỉnh sửa

        ItineraryItem first =
                byId.get(request.itemId());

        requireEditable(first, trip);

        Set<Long> changed = new HashSet<>();

        changed.add(
                first.getDay().getDayId()
        );

        // Lưu các chặng trước khi chỉnh sửa

        Map<Long, Route> before =
                previousRoutes(trip);

        // =================================================
        // TRƯỜNG HỢP 1. HOÁN ĐỔI HAI ĐỊA ĐIỂM
        // =================================================

        if (request.swapWithItemId() != null) {

            if (request.placeId() != null

                    || request.startTime() != null

                    || request.endTime() != null) {

                throw invalid(
                        "Hoán đổi không được kèm thay đổi giờ hoặc địa điểm."
                );
            }

            if (request.itemId().equals(
                    request.swapWithItemId()
            )) {

                throw invalid(
                        "Hãy chọn hoạt động khác."
                );
            }

            ItineraryItem second =
                    byId.get(request.swapWithItemId());

            requireEditable(second, trip);

            requireDestination(
                    first.getPlace(),
                    plan
            );

            requireDestination(
                    second.getPlace(),
                    plan
            );

            changed.add(
                    second.getDay().getDayId()
            );

            swap(first, second);

        } else {

            // =============================================
            // TRƯỜNG HỢP 2. ĐỔI GIỜ HOẶC THAY ĐỊA ĐIỂM
            // =============================================

            if (request.startTime() == null

                    || request.endTime() == null

                    || !request.endTime().isAfter(
                    request.startTime()
            )) {

                throw invalid(
                        "Hãy nhập đủ giờ. Giờ kết thúc phải sau giờ bắt đầu."
                );
            }

            // Kiểm tra người dùng có thay đổi địa điểm không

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

            first.setStartTime(
                    request.startTime()
            );

            first.setEndTime(
                    request.endTime()
            );
        }

        // BƯỚC 7. Kiểm tra và cập nhật lại toàn chuyến đi

        refresh(
                plan,
                trip,
                changed,
                before,
                true
        );
    }

    // =====================================================
    // LẤY DANH SÁCH NGÀY VÀ HOẠT ĐỘNG
    // Gọi trong transaction đã khóa TravelPlan
    // =====================================================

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

            trip.add(
                    new DayRows(
                            day,
                            rows,
                            locked
                    )
            );
        }

        return trip;
    }

    // =====================================================
    // KIỂM TRA QUYỀN CHỈNH SỬA HOẠT ĐỘNG
    // =====================================================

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

    // =====================================================
    // KIỂM TRA ĐỊA ĐIỂM THUỘC TỈNH THÀNH CỦA CHUYẾN ĐI
    // =====================================================

    private void requireDestination(
            Place place,
            TravelPlan plan
    ) {

        if (!"ACTIVE".equals(place.getStatus())) {

            throw invalid(
                    "Địa điểm chưa hoạt động."
            );
        }

        if (!plan.includesProvince(
                place.getProvince()
        )) {

            throw invalid(
                    "Địa điểm phải thuộc tỉnh/thành của chuyến đi."
            );
        }
    }

    // =====================================================
    // HOÁN ĐỔI HAI ĐỊA ĐIỂM
    // Giữ nguyên khung giờ của từng hoạt động
    // =====================================================

    private void swap(
            ItineraryItem a,
            ItineraryItem b
    ) {

        Place place = a.getPlace();

        BigDecimal cost = a.getEstimatedCost();

        String notes = a.getNotes();

        a.setPlace(
                b.getPlace()
        );

        a.setEstimatedCost(
                b.getEstimatedCost()
        );

        a.setNotes(
                b.getNotes()
        );

        b.setPlace(place);

        b.setEstimatedCost(cost);

        b.setNotes(notes);

        // Cho phép kiểm tra thời tiết lại sau khi đổi điểm

        a.setWeatherNotifiedDate(null);

        b.setWeatherNotifiedDate(null);
    }

    // =====================================================
    // THAY THẾ ĐỊA ĐIỂM
    // =====================================================

    private void replace(
            TravelPlan plan,
            ItineraryItem item,
            Long placeId,
            Collection<ItineraryItem> all
    ) {

        Place place = places.findById(placeId)
                .orElseThrow(this::notFound);

        requireDestination(
                place,
                plan
        );

        // Không cho phép thêm trùng địa điểm

        if (all.stream().anyMatch(
                i -> placeId.equals(
                        i.getPlace().getPlaceId()
                )
        )) {

            throw conflict(
                    "Địa điểm này đã có trong lịch trình. "
                            + "Hãy dùng chức năng hoán đổi."
            );
        }

        Long oldId = item.getPlace().getPlaceId();

        Long planId = plan.getPlanId();

        item.setPlace(place);

        item.setEstimatedCost(
                referenceCost(place, plan)
        );

        item.setWeatherNotifiedDate(null);

        // Đồng bộ lại danh sách địa điểm đã chọn

        if (all.stream().noneMatch(
                i -> oldId.equals(
                        i.getPlace().getPlaceId()
                )
        )) {

            selected
                    .findByPlanPlanIdAndPlacePlaceId(
                            planId,
                            oldId
                    )
                    .ifPresent(selected::delete);
        }

        if (!selected.existsByPlanPlanIdAndPlacePlaceId(
                planId,
                placeId
        )) {

            PlanPlace row = new PlanPlace();

            row.setPlan(plan);

            row.setPlace(place);

            row.setPriority(0);

            row.setSource("USER");

            selected.save(row);
        }
    }

    // =====================================================
    // KIỂM TRA HOẠT ĐỘNG ĐÃ CÓ ĐỦ GIỜ
    // =====================================================

    private static boolean timed(
            ItineraryItem item
    ) {

        return item.getStartTime() != null
                && item.getEndTime() != null;
    }

    // =====================================================
    // XÁC ĐỊNH MỘT CHẶNG DI CHUYỂN
    // =====================================================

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

    // =====================================================
    // LƯU DANH SÁCH CÁC CHẶNG TRƯỚC KHI CHỈNH SỬA
    // =====================================================

    Map<Long, Route> previousRoutes(
            List<DayRows> trip
    ) {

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

    // =====================================================
    // KIỂM TRA LẠI TOÀN BỘ LỊCH TRÌNH
    // =====================================================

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

            List<ItineraryItem> rows =
                    new ArrayList<>();

            for (ItineraryItem item : day.rows()) {

                if (!"PLANNED".equals(item.getStatus())) {
                    continue;
                }

                rows.add(item);

                // Chỉ lấy điểm đã có giờ để tính tuyến

                if (timed(item)) {
                    points.add(item.getPlace());
                }
            }

            // Sắp xếp lại những ngày bị chỉnh sửa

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

        // Xây dựng ma trận dùng chung cho toàn chuyến

        Matrix matrix = distanceMatrix.build(
                plan,
                points
        );

        Map<Long, List<String>> local =
                new HashMap<>();

        // Kiểm tra chi tiết những ngày bị ảnh hưởng

        for (DayRows day : routes) {

            if (changed.contains(
                    day.day().getDayId()
            )) {

                validateDay(
                        plan,
                        day,
                        matrix,
                        before,
                        local
                );
            }
        }

        // Kiểm tra di chuyển lặp giữa nhiều ngày

        Map<Long, String> repeated =
                repeatedAreas(
                        routes,
                        points,
                        matrix
                );

        // Cập nhật hoặc xóa cảnh báo đã hết hiệu lực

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

    // =====================================================
    // SẮP XẾP LẠI THỨ TỰ HOẠT ĐỘNG THEO GIỜ
    // =====================================================

    private void sortRows(
            List<ItineraryItem> rows,
            List<ItineraryItem> all
    ) {

        var old = new ArrayList<>(rows);

        // Điểm có giờ được xếp trước
        // Điểm chưa có giờ được đưa xuống cuối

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

        if ((long) max + rows.size()
                > Integer.MAX_VALUE) {

            throw conflict(
                    "Thứ tự hoạt động đã đạt giới hạn."
            );
        }

        // Giữ các vị trí của hoạt động không còn là PLANNED

        List<Integer> slots = old.stream()
                .map(ItineraryItem::getItemOrder)
                .toList();

        // Giai đoạn 1. Chuyển sang thứ tự tạm
        // Tránh vi phạm UNIQUE(day_id, item_order)

        for (int i = 0; i < rows.size(); i++) {

            rows.get(i).setItemOrder(
                    max + i + 1
            );
        }

        items.flush();

        // Giai đoạn 2. Gán thứ tự chính thức

        for (int i = 0; i < rows.size(); i++) {

            rows.get(i).setItemOrder(
                    slots.get(i) == null
                            ? i + 1
                            : slots.get(i)
            );
        }

        items.flush();
    }

    // =====================================================
    // KIỂM TRA LỊCH TRÌNH TRONG NGÀY
    // =====================================================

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

            // =============================================
            // ĐỊA ĐIỂM CHƯA CÓ KHUNG GIỜ
            // =============================================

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

            // =============================================
            // KIỂM TRA GIỜ MỞ CỬA
            // =============================================

            checkOpeningHours(
                    item,
                    date,
                    alerts
            );

            // =============================================
            // TÍNH LẠI THỜI GIAN VÀ KHOẢNG CÁCH
            // =============================================

            Leg leg = previous == null

                    ? new Leg(
                    0,
                    0,
                    false
            )

                    : matrix.leg(
                    previous.getPlace(),
                    item.getPlace()
            );

            Integer minutes = leg.minutes();

            item.setTravelTimeMinutes(minutes);

            item.setTravelDistanceMeters(
                    leg.distanceMeters()
            );

            // Xóa phương tiện cũ nếu tuyến đường thay đổi

            if (!Objects.equals(
                    before.get(item.getItemId()),
                    route(previous, item)
            )) {

                item.setTransportMode(null);
            }

            // =============================================
            // KIỂM TRA DỮ LIỆU DI CHUYỂN
            // =============================================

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

            // =============================================
            // KIỂM TRA TRÙNG GIỜ VÀ THỜI GIAN NGHỈ
            // =============================================

            if (previous != null) {

                long gap = ChronoUnit.MINUTES.between(
                        previous.getEndTime(),
                        item.getStartTime()
                );

                // Kiểm tra cả trường hợp một hoạt động dài
                // bao trùm nhiều hoạt động phía sau

                if (item.getStartTime().isBefore(latestEnd)) {

                    alerts.add(
                            "Hoạt động bị trùng thời gian với hoạt động trước."
                    );

                } else if (minutes != null
                        && gap < minutes) {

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

        // =================================================
        // TỔNG HỢP CẢNH BÁO CỦA NGÀY
        // =================================================

        List<String> daily = new ArrayList<>();

        if (data.rows().isEmpty()) {

            daily.add(
                    "Ngày này chưa có địa điểm tham quan."
            );
        }

        // Cảnh báo tổng thời gian di chuyển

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

        // Kiểm tra nhịp độ du lịch

        int limit = switch (
                Objects.toString(
                        plan.getTravelPace(),
                        "BALANCED"
                )
                ) {

            case "RELAXED" -> 3;

            case "PACKED" -> 6;

            default -> 4;
        };

        if (data.rows().size() > limit) {

            daily.add(
                    "Số lượng hoạt động vượt quá nhịp độ du lịch đã chọn."
            );
        }

        // Cảnh báo hoạt động chưa có giờ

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

    // =====================================================
    // KIỂM TRA GIỜ MỞ CỬA CỦA ĐỊA ĐIỂM
    // =====================================================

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

    // =====================================================
    // KIỂM TRA HAI ĐỊA ĐIỂM CÓ GẦN NHAU
    // =====================================================

    private boolean near(
            Matrix matrix,
            Place a,
            Place b
    ) {

        Integer ab = matrix.leg(a, b).minutes();

        Integer ba = matrix.leg(b, a).minutes();

        return ab != null

                && ba != null

                && Math.max(ab, ba) <= LOCAL_MINUTES;
    }

    // =====================================================
    // PHÂN NHÓM ĐỊA ĐIỂM THEO KHU VỰC
    // =====================================================

    private Map<Long, Integer> areaOf(
            List<Place> points,
            Matrix matrix
    ) {

        List<List<Place>> groups =
                new ArrayList<>();

        Map<Long, Integer> ids =
                new HashMap<>();

        for (Place p : points.stream()
                .sorted(
                        Comparator.comparing(Place::getPlaceId)
                )
                .toList()) {

            if (ids.containsKey(p.getPlaceId())) {
                continue;
            }

            int k = 0;

            while (k < groups.size()

                    && !groups.get(k).stream()
                    .allMatch(q -> near(matrix, p, q))) {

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
    // KIỂM TRA DI CHUYỂN LẶP GIỮA CÁC KHU VỰC XA
    // =====================================================

    private Map<Long, String> repeatedAreas(
            List<DayRows> trip,
            List<Place> points,
            Matrix matrix
    ) {

        Map<Long, String> result =
                new HashMap<>();

        if (trip.size() < 2) {
            return result;
        }

        Map<Long, Integer> areas = areaOf(
                points,
                matrix
        );

        Map<AreaPair, Map<Integer, Crossing>> pairs =
                new LinkedHashMap<>();

        // Kiểm tra tất cả ngày trong lịch trình

        for (DayRows day : trip) {

            ItineraryItem previous = null;

            for (ItineraryItem item : day.rows()) {

                // Bỏ qua địa điểm chưa có giờ

                if (!timed(item)) {
                    continue;
                }

                if (previous != null) {

                    Place from = previous.getPlace();

                    Place to = item.getPlace();

                    Integer minutes =
                            item.getTravelTimeMinutes();

                    if (minutes == null) {

                        minutes = matrix.leg(
                                from,
                                to
                        ).minutes();
                    }

                    int a = areas.get(
                            from.getPlaceId()
                    );

                    int b = areas.get(
                            to.getPlaceId()
                    );

                    // Chỉ kiểm tra các chặng xa khác khu vực

                    if (minutes != null

                            && minutes > FAR_MINUTES

                            && a != b) {

                        AreaPair pair = new AreaPair(
                                Math.min(a, b),
                                Math.max(a, b)
                        );

                        pairs.computeIfAbsent(
                                pair,
                                key -> new LinkedHashMap<>()

                        ).putIfAbsent(
                                day.day().getDayNumber(),

                                new Crossing(
                                        previous,
                                        item
                                )
                        );
                    }
                }

                previous = item;
            }
        }

        // Phát hiện cùng một cặp khu vực
        // xuất hiện trong ít nhất hai ngày

        for (var dates : pairs.values()) {

            if (dates.size() < 2) {
                continue;
            }

            Crossing first = dates.values()
                    .iterator()
                    .next();

            String numbers = String.join(
                    ", ",

                    dates.keySet().stream()
                            .map(String::valueOf)
                            .toList()
            );

            String text =
                    CROSS

                            + first.from()
                            .getPlace()
                            .getName()

                            + " và khu vực "

                            + first.to()
                            .getPlace()
                            .getName()

                            + " vào các ngày "

                            + numbers

                            + ". Hãy kiểm tra giờ mở cửa và cân nhắc gom các điểm cùng khu vào một ngày.";

            for (Crossing leg : dates.values()) {

                result.put(
                        leg.to().getItemId(),
                        text
                );
            }
        }

        return result;
    }

    // =====================================================
    // CẬP NHẬT CẢNH BÁO VÀ GIỮ GHI CHÚ CÁ NHÂN
    // =====================================================

    private void updateNotes(
            ItineraryItem item,
            List<String> local,
            String repeated
    ) {

        String old = Objects.toString(
                item.getNotes(),
                ""
        );

        // Hoạt động không thay đổi và không có cảnh báo
        // liên ngày cần cập nhật

        if (local == null

                && repeated == null

                && !old.contains(CROSS)) {

            return;
        }

        List<String> personal =
                new ArrayList<>();

        List<String> alerts = local == null

                ? new ArrayList<>()

                : new ArrayList<>(local);

        for (String line : old.lines().toList()) {

            // Giữ lại ghi chú cá nhân

            if (!line.startsWith(MARK)) {

                personal.add(line);

            } else if (local == null) {

                // Ngày này không bị chỉnh sửa trực tiếp
                // Giữ cảnh báo riêng của hoạt động

                String previous = line.substring(
                        MARK.length()
                ).trim();

                int cut = previous.indexOf(CROSS);

                // Xóa cảnh báo liên ngày cũ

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

        // Thêm cảnh báo liên ngày mới

        if (repeated != null) {

            alerts.add(repeated);
        }

        if (!alerts.isEmpty()) {

            personal.add(
                    0,

                    MARK
                            + " "
                            + String.join(" ", alerts)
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

    // =====================================================
    // TÍNH CHI PHÍ THAM KHẢO
    // =====================================================

    private BigDecimal referenceCost(
            Place place,
            TravelPlan plan
    ) {

        PlacePrice fee = prices
                .findByPlacePlaceIdOrderByPriceIdAsc(
                        place.getPlaceId()
                )
                .stream()

                .filter(p ->
                        p.getAmount() != null

                                && Objects.equals(
                                plan.getCurrency(),
                                p.getCurrency()
                        )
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

    // =====================================================
    // XỬ LÝ NGOẠI LỆ
    // =====================================================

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