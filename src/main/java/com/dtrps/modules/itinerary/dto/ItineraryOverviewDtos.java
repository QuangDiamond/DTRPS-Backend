package com.dtrps.modules.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.dtrps.modules.itinerary.service.TravelDistanceMatrixService.FAR_MINUTES;
import static com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY;

public final class ItineraryOverviewDtos {

    private ItineraryOverviewDtos() {}

    private static final String MARK =
            "[Cảnh báo lịch trình]";

    // =====================================================
    // 1. TÁCH DANH SÁCH CẢNH BÁO
    // =====================================================

    private static List<String> warningLines(
            String text,
            boolean markedOnly
    ) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        return text.lines()

                // Đối với hoạt động, chỉ lấy dòng cảnh báo hệ thống
                .filter(line ->
                        !markedOnly || line.startsWith(MARK)
                )

                // Loại bỏ ký hiệu cảnh báo khỏi nội dung hiển thị
                .map(line ->
                        line.startsWith(MARK)
                                ? line.substring(MARK.length())
                                : line
                )

                .map(String::strip)

                .filter(line -> !line.isEmpty())

                // Loại bỏ cảnh báo trùng lặp
                .distinct()

                .toList();
    }

    // =====================================================
    // 2. THÔNG TIN MỘT HOẠT ĐỘNG
    // =====================================================

    public record ActivityResponse(
            Long itemId,
            Integer itemOrder,

            Long placeId,
            String placeName,
            String placeAddress,
            String imageUrl,

            Double latitude,
            Double longitude,

            LocalTime startTime,
            LocalTime endTime,

            BigDecimal estimatedCost,

            Long transportModeId,
            String transportModeName,

            Integer travelTimeMinutes,

            String notes,
            String status,

            Long travelDistanceMeters
    ) {

        // Giữ constructor cũ có tọa độ
        public ActivityResponse(
                Long itemId,
                Integer itemOrder,
                Long placeId,
                String placeName,
                String placeAddress,
                Double latitude,
                Double longitude,
                LocalTime startTime,
                LocalTime endTime,
                BigDecimal estimatedCost,
                Long transportModeId,
                String transportModeName,
                Integer travelTimeMinutes,
                String notes,
                String status
        ) {
            this(
                    itemId,
                    itemOrder,

                    placeId,
                    placeName,
                    placeAddress,

                    null,

                    latitude,
                    longitude,

                    startTime,
                    endTime,

                    estimatedCost,

                    transportModeId,
                    transportModeName,

                    travelTimeMinutes,

                    notes,
                    status,

                    null
            );
        }

        // Giữ constructor cũ chưa có tọa độ
        public ActivityResponse(
                Long itemId,
                Integer itemOrder,
                Long placeId,
                String placeName,
                String placeAddress,
                LocalTime startTime,
                LocalTime endTime,
                BigDecimal estimatedCost,
                Long transportModeId,
                String transportModeName,
                Integer travelTimeMinutes,
                String notes,
                String status
        ) {
            this(
                    itemId,
                    itemOrder,

                    placeId,
                    placeName,
                    placeAddress,

                    null,
                    null,
                    null,

                    startTime,
                    endTime,

                    estimatedCost,

                    transportModeId,
                    transportModeName,

                    travelTimeMinutes,

                    notes,
                    status,

                    null
            );
        }

        // Kiểm tra hoạt động còn trong kế hoạch
        private boolean planned() {

            return "PLANNED".equals(status);
        }

        // Kiểm tra hoạt động đã có khung giờ hay chưa
        @JsonProperty(
                value = "hasTimeSlot",
                access = READ_ONLY
        )
        public boolean hasTimeSlot() {

            return startTime != null
                    && endTime != null;
        }

        // Danh sách cảnh báo riêng của hoạt động
        @JsonProperty(
                value = "warnings",
                access = READ_ONLY
        )
        public List<String> warnings() {

            return warningLines(
                    notes,
                    true
            );
        }

        // Ghi chú cá nhân của người dùng
        @JsonProperty(
                value = "personalNotes",
                access = READ_ONLY
        )
        public String personalNotes() {

            if (notes == null || notes.isBlank()) {
                return null;
            }

            if (!notes.contains(MARK)) {
                return notes;
            }

            String personal = notes.lines()

                    // Loại bỏ dòng cảnh báo do hệ thống tạo ra
                    .filter(line ->
                            !line.startsWith(MARK)
                    )

                    .collect(
                            Collectors.joining("\n")
                    );

            return personal.isBlank()
                    ? null
                    : personal;
        }
    }

    // =====================================================
    // 3. THỐNG KÊ DI CHUYỂN TRONG NGÀY
    // =====================================================

    public record TravelSummary(

            // Số hoạt động đã được xếp giờ
            int scheduledCount,

            // Số hoạt động chưa được xếp giờ
            int unscheduledCount,

            // Tổng số chặng di chuyển
            int legCount,

            // Số chặng đã biết thời gian
            int knownLegCount,

            // Số chặng chưa biết thời gian
            int unknownLegCount,

            // Số chặng di chuyển quá 60 phút
            int longTravelCount,

            // Tổng thời gian của các chặng đã biết
            long knownTravelMinutes,

            // Tổng thời gian nếu đầy đủ dữ liệu
            Long totalTravelMinutes,

            // Tổng khoảng cách nếu đầy đủ dữ liệu
            Long totalTravelDistanceMeters

    ) {}

    // =====================================================
    // 4. THÔNG TIN MỘT NGÀY TRONG LỊCH TRÌNH
    // =====================================================

    public record DayResponse(

            Long dayId,

            Integer dayNumber,

            LocalDate visitDate,

            String title,

            String notes,

            BigDecimal estimatedCost,

            List<ActivityResponse> activities

    ) {

        // Đảm bảo danh sách hoạt động không bị null
        public DayResponse {

            activities = activities == null
                    ? List.of()
                    : List.copyOf(activities);
        }

        // Danh sách cảnh báo chung của ngày
        @JsonProperty(
                value = "warnings",
                access = READ_ONLY
        )
        public List<String> warnings() {

            return warningLines(
                    notes,
                    false
            );
        }

        // Kiểm tra ngày này có cảnh báo hay không
        @JsonProperty(
                value = "hasWarnings",
                access = READ_ONLY
        )
        public boolean hasWarnings() {

            return !warnings().isEmpty()

                    || activities.stream()

                    .anyMatch(activity ->
                            activity.planned()
                                    && !activity.warnings().isEmpty()
                    );
        }

        // =================================================
        // TÍNH TOÁN THỐNG KÊ DI CHUYỂN TRONG NGÀY
        // =================================================

        @JsonProperty(
                value = "travelSummary",
                access = READ_ONLY
        )
        public TravelSummary travelSummary() {

            int scheduled = 0;

            int pending = 0;

            int known = 0;

            int longLegs = 0;

            long minutes = 0;

            long meters = 0;

            boolean distanceComplete = true;

            // ItineraryOverviewService đã trả hoạt động
            // theo đúng thứ tự itemOrder.
            for (ActivityResponse activity : activities) {

                // Chỉ tính hoạt động đang nằm trong kế hoạch
                if (!activity.planned()) {
                    continue;
                }

                // Đếm hoạt động chưa được xếp giờ
                if (!activity.hasTimeSlot()) {

                    pending++;

                    continue;
                }

                scheduled++;

                // Điểm tham quan đầu tiên trong ngày
                // chưa có chặng từ địa điểm trước đó
                if (scheduled == 1) {
                    continue;
                }

                // Tính tổng thời gian di chuyển
                Integer time =
                        activity.travelTimeMinutes();

                if (time != null) {

                    known++;

                    minutes += time;

                    // Chặng di chuyển quá 60 phút
                    if (time > FAR_MINUTES) {

                        longLegs++;
                    }
                }

                // Tính tổng khoảng cách di chuyển
                Long distance =
                        activity.travelDistanceMeters();

                if (distance == null) {

                    distanceComplete = false;

                } else {

                    meters += distance;
                }
            }

            // N địa điểm có giờ sẽ có N - 1 chặng
            int legs = Math.max(
                    0,
                    scheduled - 1
            );

            // Số chặng còn thiếu thời gian
            int unknown = legs - known;

            return new TravelSummary(

                    scheduled,

                    pending,

                    legs,

                    known,

                    unknown,

                    longLegs,

                    minutes,

                    // Chỉ trả tổng thời gian khi đủ dữ liệu
                    unknown == 0
                            ? minutes
                            : null,

                    // Chỉ trả tổng khoảng cách khi đủ dữ liệu
                    legs > 0 && distanceComplete
                            ? meters
                            : null
            );
        }
    }

    // =====================================================
    // 5. CẢNH BÁO DI CHUYỂN GIỮA CÁC KHU VỰC XA NHAU
    // =====================================================

    public record AreaWarning(

            // Nội dung cảnh báo
            String message,

            // Danh sách các ngày liên quan
            List<Integer> dayNumbers

    ) {}

    // =====================================================
    // 6. THÔNG TIN TỔNG QUAN TOÀN BỘ LỊCH TRÌNH
    // =====================================================

    public record OverviewResponse(

            Long itineraryId,

            Long planId,

            String planTitle,

            String destination,

            String itineraryTitle,

            Integer versionNumber,

            String generationSource,

            String status,

            String currency,

            String itineraryNotes,

            LocalDate startDate,

            LocalDate endDate,

            BigDecimal budget,

            BigDecimal totalEstimatedCost,

            List<DayResponse> days

    ) {

        // Đảm bảo danh sách ngày không bị null
        public OverviewResponse {

            days = days == null
                    ? List.of()
                    : List.copyOf(days);
        }

        // =================================================
        // ĐẾM SỐ NGÀY CÓ CẢNH BÁO
        // =================================================

        @JsonProperty(
                value = "warningDayCount",
                access = READ_ONLY
        )
        public long warningDayCount() {

            return days.stream()

                    .filter(DayResponse::hasWarnings)

                    .count();
        }

        // =================================================
        // TỔNG HỢP CẢNH BÁO DI CHUYỂN GIỮA CÁC KHU VỰC
        // =================================================

        @JsonProperty(
                value = "areaWarnings",
                access = READ_ONLY
        )
        public List<AreaWarning> areaWarnings() {

            Map<String, Set<Integer>> grouped =
                    new LinkedHashMap<>();

            // Duyệt tất cả các ngày trong lịch trình
            for (DayResponse day : days) {

                for (String message : day.warnings()) {

                    // Nhận biết cảnh báo khu vực do
                    // bộ xếp lịch và bộ chỉnh sửa tạo ra
                    if (
                            !message.startsWith(
                                    "Lịch có chặng dài giữa khu vực "
                            )

                                    && !message.startsWith(
                                    "Lịch ban đầu có chặng dài giữa khu vực "
                            )
                    ) {
                        continue;
                    }

                    // Gom các cảnh báo giống nhau
                    // và lưu những ngày bị ảnh hưởng
                    grouped.computeIfAbsent(
                                    message,
                                    key -> new LinkedHashSet<>()
                            )
                            .add(day.dayNumber());
                }
            }

            // Mỗi nội dung cảnh báo chỉ xuất hiện một lần
            return grouped.entrySet()
                    .stream()

                    .map(entry ->
                            new AreaWarning(

                                    entry.getKey(),

                                    List.copyOf(
                                            entry.getValue()
                                    )
                            )
                    )

                    .toList();
        }
    }
}