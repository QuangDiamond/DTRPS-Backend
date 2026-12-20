package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.TripNavigationDtos;
import com.dtrps.modules.itinerary.entity.ActivityProgress;
import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.entity.TripDayProgress;
import com.dtrps.modules.itinerary.entity.TripProgress;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.maps.dto.RouteResponse;
import com.dtrps.modules.maps.service.GeoDistance;
import com.dtrps.modules.maps.service.MapService;
import com.dtrps.modules.poi.entity.Place;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class TripNavigationService {

    // =====================================================
    // 1. CẤU HÌNH TRẠNG THÁI VÀ PHƯƠNG TIỆN
    // =====================================================

    private static final String ACTIVE = "ACTIVE";

    private static final String IN_PROGRESS = "IN_PROGRESS";

    private static final String PLANNED = "PLANNED";

    private static final Set<String> VEHICLES =
            Set.of(
                    "car",
                    "bike",
                    "taxi",
                    "truck",
                    "hd"
            );

    // Khoảng cách GPS tối đa cho phép là 2.500 km.
    static final double MAX_NAVIGATION_METERS = 2_500_000;

    // Bán kính tối thiểu để xác định đã đến nơi.
    static final double ARRIVAL_MIN_METERS = 50;

    // Bán kính tối đa để xác định đã đến nơi.
    static final double ARRIVAL_MAX_METERS = 100;

    // GPS có sai số trên 200 m được xem là độ chính xác thấp.
    static final double LOW_ACCURACY_METERS = 200;

    // =====================================================
    // 2. REPOSITORY VÀ SERVICE
    // =====================================================

    private final TravelPlanRepository planRepository;

    private final ItineraryRepository itineraryRepository;

    private final ItineraryDayRepository dayRepository;

    private final ItineraryItemRepository itemRepository;

    private final TripProgressRepository tripProgressRepository;

    private final TripDayProgressRepository dayProgressRepository;

    private final ActivityProgressRepository activityProgressRepository;

    private final MapService mapService;

    public TripNavigationService(
            TravelPlanRepository planRepository,
            ItineraryRepository itineraryRepository,
            ItineraryDayRepository dayRepository,
            ItineraryItemRepository itemRepository,
            TripProgressRepository tripProgressRepository,
            TripDayProgressRepository dayProgressRepository,
            ActivityProgressRepository activityProgressRepository,
            MapService mapService
    ) {
        this.planRepository = planRepository;
        this.itineraryRepository = itineraryRepository;
        this.dayRepository = dayRepository;
        this.itemRepository = itemRepository;
        this.tripProgressRepository = tripProgressRepository;
        this.dayProgressRepository = dayProgressRepository;
        this.activityProgressRepository = activityProgressRepository;
        this.mapService = mapService;
    }

    // =====================================================
    // 3. LẤY TUYẾN ĐƯỜNG ĐẾN ĐỊA ĐIỂM TIẾP THEO
    // =====================================================

    @Transactional(readOnly = true)
    public TripNavigationDtos.NextRouteResponse getNextRoute(
            Long userId,
            Long planId,
            Integer dayNumber,
            double fromLat,
            double fromLng,
            Double accuracyMeters,
            String vehicle
    ) {

        // Kiểm tra tọa độ GPS hiện tại.
        if (!isValidCoordinates(fromLat, fromLng)) {

            throw badRequest(
                    "GPS hiện tại không có tọa độ hợp lệ"
            );
        }

        // Kiểm tra độ chính xác GPS.
        if (accuracyMeters != null
                && (
                !Double.isFinite(accuracyMeters)
                        || accuracyMeters < 0
                        || accuracyMeters > 1_000_000
        )) {

            throw badRequest(
                    "Sai số GPS không hợp lệ"
            );
        }

        // Chuẩn hóa phương tiện.
        String mode = normalizeVehicle(vehicle);

        // Kiểm tra quyền sở hữu kế hoạch du lịch.
        TravelPlan plan = planRepository
                .findByPlanIdAndUserUserId(
                        planId,
                        userId
                )
                .orElseThrow(() ->
                        notFound(
                                "Không tìm thấy kế hoạch du lịch"
                        )
                );

        // Chuyến đi phải đang diễn ra.
        if (!IN_PROGRESS.equals(plan.getStatus())) {

            throw conflict(
                    "Chuyến đi chưa bắt đầu hoặc không còn đang diễn ra"
            );
        }

        // Lấy phiên bản lịch trình ACTIVE mới nhất.
        Itinerary itinerary = itineraryRepository
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        planId,
                        ACTIVE
                )
                .orElseThrow(() ->
                        notFound(
                                "Kế hoạch chưa có lịch trình ACTIVE"
                        )
                );

        Long itineraryId = itinerary.getItineraryId();

        // Xác định ngày đang thực hiện.
        ItineraryDay day = findDay(
                itineraryId,
                dayNumber
        );

        // Kiểm tra tiến độ chuyến đi và tiến độ ngày.
        Long progressId = requireRunningDay(
                itineraryId,
                day.getDayId()
        );

        // Chọn hoạt động hợp lệ tiếp theo.
        ItineraryItem next = nextStop(
                progressId,
                day.getDayId()
        );

        Place destination = next.getPlace();

        // Giữ đúng điểm được chọn.
        // Thiếu tọa độ thì báo lỗi để người dùng quyết định.
        if (destination == null
                || !isValidCoordinates(
                destination.getLatitude(),
                destination.getLongitude()
        )) {

            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Địa điểm tiếp theo chưa có tọa độ hợp lệ để chỉ đường"
            );
        }

        double toLat = destination.getLatitude();

        double toLng = destination.getLongitude();

        // Tính khoảng cách đường chim bay.
        double meters = GeoDistance.meters(
                fromLat,
                fromLng,
                toLat,
                toLng
        );

        // Kiểm tra GPS quá xa điểm đến.
        if (meters > MAX_NAVIGATION_METERS) {

            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vị trí GPS hiện tại cách địa điểm khoảng "
                            + Math.round(meters / 1000)
                            + " km nên có vẻ không đúng. "
                            + "Hãy kiểm tra lại định vị hoặc chọn vị trí xuất phát trên bản đồ"
            );
        }

        // Kiểm tra người dùng đã đến nơi hay chưa.
        boolean arrived = isArrived(
                meters,
                accuracyMeters
        );

        boolean lowAccuracy =
                accuracyMeters != null
                        && accuracyMeters > LOW_ACCURACY_METERS;

        // GPS chỉ gợi ý đã đến.
        // Người dùng vẫn tự xác nhận hoàn thành.
        //
        // Nếu đã đến nơi thì không gọi Goong Directions.
        RouteResponse route = arrived

                ? arrivedRoute(meters)

                : mapService.directions(
                fromLat,
                fromLng,
                toLat,
                toLng,
                mode
        );

        // Trả thông tin tuyến đường cho Frontend.
        return new TripNavigationDtos.NextRouteResponse(
                plan.getPlanId(),
                itineraryId,

                day.getDayId(),
                day.getDayNumber(),

                next.getItemId(),
                next.getItemOrder(),

                destination.getPlaceId(),
                destination.getName(),
                destination.getAddress(),

                toLat,
                toLng,

                mode,
                route,

                Math.round(meters),

                arrived,
                lowAccuracy
        );
    }

    // =====================================================
    // 4. TÌM NGÀY TRONG LỊCH TRÌNH
    // =====================================================

    private ItineraryDay findDay(
            Long itineraryId,
            Integer dayNumber
    ) {
        if (dayNumber == null || dayNumber < 1) {

            throw badRequest(
                    "Số ngày không hợp lệ"
            );
        }

        return dayRepository
                .findByItineraryItineraryIdOrderByDayNumberAsc(
                        itineraryId
                )
                .stream()
                .filter(day ->
                        Objects.equals(
                                day.getDayNumber(),
                                dayNumber
                        )
                )
                .findFirst()
                .orElseThrow(() ->
                        notFound(
                                "Không tìm thấy ngày trong lịch trình"
                        )
                );
    }

    // =====================================================
    // 5. KIỂM TRA TIẾN ĐỘ CHUYẾN ĐI VÀ NGÀY
    // =====================================================

    private Long requireRunningDay(
            Long itineraryId,
            Long dayId
    ) {
        TripProgress progress = tripProgressRepository
                .findByItineraryItineraryId(
                        itineraryId
                )
                .orElseThrow(() ->
                        conflict(
                                "Bạn chưa bắt đầu chuyến đi"
                        )
                );

        // Kiểm tra trạng thái toàn chuyến.
        if (!IN_PROGRESS.equals(progress.getStatus())
                || progress.getCompletedAt() != null) {

            throw conflict(
                    "Chuyến đi không ở trạng thái đang diễn ra"
            );
        }

        TripDayProgress dayProgress = dayProgressRepository
                .findByProgressProgressIdAndDayDayId(
                        progress.getProgressId(),
                        dayId
                )
                .orElseThrow(() ->
                        conflict(
                                "Bạn chưa bắt đầu ngày này"
                        )
                );

        // Kiểm tra trạng thái ngày hiện tại.
        if (!IN_PROGRESS.equals(dayProgress.getStatus())
                || dayProgress.getCompletedAt() != null) {

            throw conflict(
                    "Ngày này không ở trạng thái đang diễn ra"
            );
        }

        return progress.getProgressId();
    }

    // =====================================================
    // 6. KIỂM TRA HOẠT ĐỘNG CÓ ĐỦ ĐIỀU KIỆN CHỈ ĐƯỜNG
    // =====================================================

    // Dùng chung với phần tiến độ chuyến đi.
    //
    // Một hoạt động được đưa vào tuyến đường khi:
    // - Vẫn thuộc kế hoạch.
    // - Có giờ bắt đầu.
    // - Có giờ kết thúc.
    // - Giờ kết thúc sau giờ bắt đầu.
    //
    // Điểm chờ xếp giờ vẫn được giữ trong lịch trình.

    static boolean isScheduledStop(
            ItineraryItem item
    ) {
        return item != null

                && PLANNED.equals(
                item.getStatus()
        )

                && item.getStartTime() != null

                && item.getEndTime() != null

                && item.getEndTime().isAfter(
                item.getStartTime()
        );
    }

    // =====================================================
    // 7. LẤY DANH SÁCH HOẠT ĐỘNG ĐÃ XỬ LÝ
    // =====================================================

    // Một địa điểm có thể được ghé nhiều lần.
    // Mỗi lần ghé có itemId riêng.

    static Set<Long> handledItemIds(
            List<ActivityProgress> activities
    ) {
        return activities.stream()

                .filter(a ->
                        "COMPLETED".equals(
                                a.getStatus()
                        )

                                || "SKIPPED".equals(
                                a.getStatus()
                        )
                )

                .map(a ->
                        a.getItem().getItemId()
                )

                .collect(Collectors.toSet());
    }

    // =====================================================
    // 8. XÁC ĐỊNH ĐỊA ĐIỂM TIẾP THEO
    // =====================================================

    private ItineraryItem nextStop(
            Long progressId,
            Long dayId
    ) {
        // Lấy toàn bộ hoạt động của ngày.
        List<ItineraryItem> items =
                itemRepository.findOrderedByDayId(
                        dayId
                );

        // Ngày không có địa điểm.
        if (items.isEmpty()) {

            throw conflict(
                    "Ngày này không có địa điểm để chỉ đường; "
                            + "bạn có thể hoàn thành ngày"
            );
        }

        // Lấy những hoạt động đã hoàn thành hoặc bỏ qua.
        Set<Long> handled = handledItemIds(
                activityProgressRepository
                        .findOrderedByProgressIdAndDayId(
                                progressId,
                                dayId
                        )
        );

        // Chỉ chọn hoạt động đã được xếp giờ
        // và chưa hoàn thành hoặc bỏ qua.
        //
        // Ưu tiên thứ tự người dùng đã sắp xếp,
        // kể cả sau khi kéo thả.

        return items.stream()

                .filter(
                        TripNavigationService::isScheduledStop
                )

                .filter(item ->
                        !handled.contains(
                                item.getItemId()
                        )
                )

                .min(
                        Comparator.comparing(
                                ItineraryItem::getItemOrder
                        ).thenComparing(
                                ItineraryItem::getItemId
                        )
                )

                .orElseThrow(() -> {

                    boolean waiting = items.stream()
                            .anyMatch(item ->

                                    PLANNED.equals(
                                            item.getStatus()
                                    )

                                            && !handled.contains(
                                            item.getItemId()
                                    )
                            );

                    return waiting

                            ? conflict(
                            "Không còn địa điểm đã xếp giờ để chỉ đường"
                    )

                            : conflict(
                            "Đã xử lý tất cả địa điểm; "
                                    + "hãy hoàn thành ngày tham quan"
                    );
                });
    }

    // =====================================================
    // 9. KIỂM TRA NGƯỜI DÙNG ĐÃ ĐẾN NƠI
    // =====================================================

    static boolean isArrived(
            double straightLineMeters,
            Double accuracyMeters
    ) {
        double radius = accuracyMeters == null

                ? ARRIVAL_MIN_METERS

                : Math.min(
                ARRIVAL_MAX_METERS,
                Math.max(
                        ARRIVAL_MIN_METERS,
                        accuracyMeters
                )
        );

        return straightLineMeters <= radius;
    }

    // =====================================================
    // 10. TẠO RESPONSE KHI ĐÃ ĐẾN ĐỊA ĐIỂM
    // =====================================================

    private static RouteResponse arrivedRoute(
            double straightLineMeters
    ) {
        long meters = Math.round(
                straightLineMeters
        );

        return new RouteResponse(
                meters,
                0,
                meters + " m",
                "0 phút",
                "",
                List.of()
        );
    }

    // =====================================================
    // 11. CHUẨN HÓA PHƯƠNG TIỆN
    // =====================================================

    private static String normalizeVehicle(
            String vehicle
    ) {
        String value = vehicle == null
                || vehicle.isBlank()

                ? "car"

                : vehicle.trim()
                .toLowerCase(Locale.ROOT);

        if (!VEHICLES.contains(value)) {

            throw badRequest(
                    "Phương tiện phải là car, bike, taxi, truck hoặc hd"
            );
        }

        return value;
    }

    // =====================================================
    // 12. KIỂM TRA TỌA ĐỘ
    // =====================================================

    private static boolean isValidCoordinates(
            Double latitude,
            Double longitude
    ) {
        return latitude != null

                && longitude != null

                && Double.isFinite(latitude)

                && Double.isFinite(longitude)

                && Math.abs(latitude) <= 90.0

                && Math.abs(longitude) <= 180.0;
    }

    // =====================================================
    // 13. XỬ LÝ NGOẠI LỆ
    // =====================================================

    private static ApiException badRequest(
            String message
    ) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                message
        );
    }

    private static ApiException notFound(
            String message
    ) {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                message
        );
    }

    private static ApiException conflict(
            String message
    ) {
        return new ApiException(
                HttpStatus.CONFLICT,
                message
        );
    }
}