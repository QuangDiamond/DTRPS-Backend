package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.ItineraryOverviewDtos.ActivityResponse;
import com.dtrps.modules.itinerary.dto.ItineraryOverviewDtos.DayResponse;
import com.dtrps.modules.itinerary.dto.ItineraryOverviewDtos.OverviewResponse;
import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.ItineraryDayRepository;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.ItineraryRepository;
import com.dtrps.modules.itinerary.repository.ItinerarySummaryRepository;
import com.dtrps.modules.itinerary.repository.ItinerarySummaryRepository.DaySummary;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceImage;
import com.dtrps.modules.poi.entity.TransportMode;
import com.dtrps.modules.poi.repository.PlaceImageRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Transactional(readOnly = true)
public class ItineraryOverviewService {

    // =====================================================
    // CÁC DẤU HIỆU NHẬN BIẾT CẢNH BÁO CỦA HỆ THỐNG
    // =====================================================

    private static final String MARK =
            "[Cảnh báo lịch trình]";

    private static final Pattern AREA = Pattern.compile(
            "Lịch (?:ban đầu )?có chặng dài giữa khu vực "
    );

    private static final String TOTAL =
            "Tổng thời gian di chuyển dự kiến ";

    private static final String MINIMUM =
            "Thời gian di chuyển dự kiến ít nhất ";

    private static final Pattern PENDING = Pattern.compile(
            "\\d+ (?:hoạt động|địa điểm) chưa có khung giờ phù hợp\\..*"
    );

    // =====================================================
    // REPOSITORIES
    // =====================================================

    private final ItineraryRepository itineraries;
    private final ItineraryDayRepository days;
    private final ItineraryItemRepository items;
    private final ItinerarySummaryRepository summaries;
    private final PlaceImageRepository images;

    public ItineraryOverviewService(
            ItineraryRepository itineraries,
            ItineraryDayRepository days,
            ItineraryItemRepository items,
            ItinerarySummaryRepository summaries,
            PlaceImageRepository images
    ) {
        this.itineraries = itineraries;
        this.days = days;
        this.items = items;
        this.summaries = summaries;
        this.images = images;
    }

    // =====================================================
    // 1. LẤY LỊCH TRÌNH ACTIVE
    // =====================================================

    public OverviewResponse getActiveOverview(
            Long userId,
            Long planId
    ) {
        Itinerary itinerary = itineraries
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        planId,
                        "ACTIVE"
                )
                .orElseThrow(this::notFound);

        return buildOverview(
                userId,
                planId,
                itinerary
        );
    }

    // =====================================================
    // 2. LẤY MỘT PHIÊN BẢN LỊCH TRÌNH CỤ THỂ
    // =====================================================

    public OverviewResponse getOverviewById(
            Long userId,
            Long planId,
            Long itineraryId
    ) {
        Itinerary itinerary = itineraries
                .findById(itineraryId)
                .orElseThrow(this::notFound);

        return buildOverview(
                userId,
                planId,
                itinerary
        );
    }

    // =====================================================
    // 3. TỔNG HỢP TOÀN BỘ LỊCH TRÌNH
    // =====================================================

    private OverviewResponse buildOverview(
            Long userId,
            Long planId,
            Itinerary itinerary
    ) {
        TravelPlan plan = itinerary.getPlan();

        // Kiểm tra quyền sở hữu kế hoạch
        if (
                userId == null
                        || !Objects.equals(
                        plan.getPlanId(),
                        planId
                )
                        || !userId.equals(
                        plan.getUser().getUserId()
                )
        ) {
            throw notFound();
        }

        Long id = itinerary.getItineraryId();

        // Lấy danh sách các ngày theo đúng thứ tự
        List<ItineraryDay> trip = days
                .findByItineraryItineraryIdOrderByDayNumberAsc(
                        id
                );

        // Lấy ngày tham quan và chi phí từ database view
        Map<Long, DaySummary> byDay = new HashMap<>();

        for (DaySummary summary :
                summaries.findDaySummaries(id)) {

            byDay.put(
                    summary.dayId(),
                    summary
            );
        }

        // Lấy tổng chi phí toàn bộ chuyến đi
        var cost = summaries.findCostSummary(id)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "Không tìm thấy dữ liệu tổng hợp chi phí."
                ));

        // Gom hoạt động theo từng ngày
        Map<Long, List<ItineraryItem>> rows =
                new HashMap<>();

        Set<Long> placeIds = new HashSet<>();

        for (ItineraryDay day : trip) {

            List<ItineraryItem> list =
                    items.findOrderedByDayId(
                            day.getDayId()
                    );

            rows.put(
                    day.getDayId(),
                    list
            );

            for (ItineraryItem item : list) {

                placeIds.add(
                        item.getPlace().getPlaceId()
                );
            }
        }

        // Lấy ảnh bìa của tất cả địa điểm trong một lần
        Map<Long, String> covers = loadCovers(
                placeIds
        );

        List<DayResponse> result = new ArrayList<>();

        // Tổng hợp từng ngày
        for (ItineraryDay day : trip) {

            Long dayId = day.getDayId();

            DaySummary summary = byDay.get(dayId);

            if (summary == null) {

                throw new ApiException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "Thiếu dữ liệu tổng hợp cho ngày "
                                + day.getDayNumber()
                );
            }

            result.add(
                    toDay(
                            day,
                            summary,
                            rows.get(dayId),
                            covers
                    )
            );
        }

        // Trả dữ liệu tổng quan lịch trình
        return new OverviewResponse(
                id,
                plan.getPlanId(),
                plan.getTitle(),
                plan.getDestination(),

                itinerary.getTitle(),
                itinerary.getVersionNumber(),
                itinerary.getGenerationSource(),
                itinerary.getStatus(),

                cost.currency(),
                itinerary.getNotes(),

                plan.getStartDate(),
                plan.getEndDate(),
                plan.getBudget(),

                cost.totalEstimatedCost(),

                result
        );
    }

    // =====================================================
    // 4. LẤY ẢNH BÌA ĐỊA ĐIỂM
    // =====================================================

    private Map<Long, String> loadCovers(
            Set<Long> placeIds
    ) {
        Map<Long, String> covers = new HashMap<>();

        if (placeIds.isEmpty()) {
            return covers;
        }

        // Repository đã ưu tiên ảnh bìa trước các ảnh khác
        for (PlaceImage image :
                images.findForPlaces(placeIds)) {

            String url = image.getImageUrl();

            if (
                    image.getPlace() != null
                            && url != null
                            && !url.isBlank()
            ) {
                covers.putIfAbsent(
                        image.getPlace().getPlaceId(),
                        url
                );
            }
        }

        return covers;
    }

    // =====================================================
    // 5. TỔNG HỢP LỊCH TRÌNH CỦA TỪNG NGÀY
    // =====================================================

    private DayResponse toDay(
            ItineraryDay day,
            DaySummary summary,
            List<ItineraryItem> rows,
            Map<Long, String> covers
    ) {
        List<ActivityResponse> activities =
                new ArrayList<>();

        // Loại bỏ cảnh báo trùng lặp và giữ thứ tự
        Set<String> warnings = new LinkedHashSet<>();

        boolean hasPrevious = false;

        // Số hoạt động chưa có giờ
        int pending = 0;

        // Số chặng chưa xác định được thời gian
        int unknown = 0;

        // Tổng thời gian di chuyển đã biết
        long minutes = 0;

        // Duyệt theo itemOrder để giữ thứ tự kéo thả
        for (ItineraryItem item : rows) {

            boolean planned =
                    "PLANNED".equals(item.getStatus());

            boolean timed =
                    item.getStartTime() != null
                            && item.getEndTime() != null;

            boolean scheduled =
                    planned && timed;

            boolean first =
                    scheduled && !hasPrevious;

            // Đếm hoạt động chưa có khung giờ
            if (planned && !timed) {
                pending++;
            }

            // Chỉ tính thời gian giữa những hoạt động
            // đã có khung giờ và còn trong kế hoạch
            if (scheduled) {

                if (hasPrevious) {

                    Integer travel =
                            item.getTravelTimeMinutes();

                    if (travel == null) {

                        unknown++;

                    } else {

                        minutes += travel;
                    }
                }

                hasPrevious = true;
            }

            // Tách cảnh báo di chuyển giữa các khu vực
            // khỏi ghi chú cá nhân của hoạt động
            String notes = activityNotes(
                    item.getNotes(),
                    warnings,
                    scheduled
            );

            activities.add(
                    toActivity(
                            item,
                            covers,
                            notes,
                            timed,
                            first
                    )
            );
        }

        // Kiểm tra và tổng hợp cảnh báo của cả ngày
        addDayWarnings(
                warnings,
                day.getNotes(),
                minutes,
                unknown,
                pending
        );

        return new DayResponse(
                day.getDayId(),
                day.getDayNumber(),
                summary.visitDate(),
                day.getTitle(),

                warnings.isEmpty()
                        ? null
                        : String.join("\n", warnings),

                summary.estimatedCost(),

                activities
        );
    }

    // =====================================================
    // 6. KIỂM TRA CẢNH BÁO CỦA TỪNG NGÀY
    // =====================================================

    private void addDayWarnings(
            Set<String> warnings,
            String saved,
            long minutes,
            int unknown,
            int pending
    ) {
        // Kiểm tra tổng thời gian di chuyển vượt ngưỡng
        boolean longDay =
                minutes
                        > TravelDistanceMatrixService.DAILY_TRAVEL_WARNING;

        String duration =
                (unknown > 0 ? MINIMUM : TOTAL)
                        + minutes
                        + " phút.";

        String travelNote =
                duration
                        + " Các địa điểm có thể ở xa nhau.";

        String pendingNote =
                pending
                        + " hoạt động chưa có khung giờ phù hợp.";

        // Đối chiếu cảnh báo đã lưu với dữ liệu hiện tại
        for (String text :
                Objects.toString(saved, "")
                        .lines()
                        .toList()) {

            String line = text.strip();

            if (line.isEmpty()) {
                continue;
            }

            // Chỉ giữ cảnh báo thời gian nếu số phút còn đúng
            if (
                    line.startsWith(TOTAL)
                            || line.startsWith(MINIMUM)
            ) {

                if (line.startsWith(duration)) {
                    travelNote = line;
                }

            } else if (
                    PENDING.matcher(line).matches()
            ) {

                // Kiểm tra số điểm chưa được xếp giờ
                if (line.startsWith(pending + " ")) {
                    pendingNote = line;
                }

            } else {

                // Giữ lại các cảnh báo khác
                warnings.add(line);
            }
        }

        // Tổng thời gian di chuyển trong ngày quá lớn
        if (longDay) {
            warnings.add(travelNote);
        }

        // Thiếu dữ liệu thời gian di chuyển
        if (unknown > 0) {

            warnings.add(
                    "Có "
                            + unknown
                            + " chặng chưa rõ thời gian di chuyển."
            );
        }

        // Vẫn còn hoạt động chưa có khung giờ
        if (pending > 0) {
            warnings.add(pendingNote);
        }
    }

    // =====================================================
    // 7. XỬ LÝ CẢNH BÁO GIỮA CÁC KHU VỰC XA NHAU
    // =====================================================

    private String activityNotes(
            String raw,
            Set<String> warnings,
            boolean scheduled
    ) {
        // Giữ nguyên ghi chú cá nhân nếu không có cảnh báo
        if (raw == null || !raw.contains(MARK)) {
            return raw;
        }

        List<String> kept = new ArrayList<>();

        for (String line : raw.split("\\R", -1)) {

            // Chỉ xử lý dòng có dấu hiệu cảnh báo hệ thống
            if (!line.startsWith(MARK)) {

                kept.add(line);

                continue;
            }

            String message = line
                    .substring(MARK.length())
                    .strip();

            Matcher area = AREA.matcher(message);

            // Cảnh báo riêng của hoạt động được giữ nguyên
            if (!area.find()) {

                kept.add(line);

                continue;
            }

            // Giữ cảnh báo riêng của địa điểm
            String local = message
                    .substring(0, area.start())
                    .strip();

            if (!local.isEmpty()) {

                kept.add(
                        MARK + " " + local
                );
            }

            // Đưa cảnh báo đi qua nhiều khu vực xa nhau
            // lên phần cảnh báo chung của ngày
            if (scheduled) {

                warnings.add(
                        message.substring(
                                area.start()
                        ).strip()
                );
            }
        }

        String notes = String.join(
                "\n",
                kept
        );

        return notes.isBlank()
                ? null
                : notes;
    }

    // =====================================================
    // 8. CHUYỂN HOẠT ĐỘNG THÀNH RESPONSE
    // =====================================================

    private ActivityResponse toActivity(
            ItineraryItem item,
            Map<Long, String> covers,
            String notes,
            boolean timed,
            boolean first
    ) {
        Place place = item.getPlace();

        TransportMode mode = item.getTransportMode();

        Integer travel =
                item.getTravelTimeMinutes();

        Long distance =
                item.getTravelDistanceMeters();

        // Hoạt động chưa có giờ thì chưa có chặng di chuyển
        if (!timed) {

            mode = null;
            travel = null;
            distance = null;

        } else if (first) {

            // Điểm tham quan đầu tiên trong ngày
            mode = null;
            travel = 0;
            distance = 0L;
        }

        return new ActivityResponse(
                item.getItemId(),
                item.getItemOrder(),

                place.getPlaceId(),
                place.getName(),
                place.getAddress(),

                covers.get(place.getPlaceId()),

                place.getLatitude(),
                place.getLongitude(),

                item.getStartTime(),
                item.getEndTime(),

                item.getEstimatedCost(),

                mode == null
                        ? null
                        : mode.getTransportModeId(),

                mode == null
                        ? null
                        : mode.getName(),

                travel,

                notes,

                item.getStatus(),

                distance
        );
    }

    // =====================================================
    // 9. XỬ LÝ NGOẠI LỆ
    // =====================================================

    private ApiException notFound() {

        return new ApiException(
                HttpStatus.NOT_FOUND,
                "Không tìm thấy lịch trình trong kế hoạch."
        );
    }
}