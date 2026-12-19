package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.entity.PlacePrice;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Chỉnh sửa trực tiếp phiên bản ACTIVE của lịch trình.
 */
@Service
public class ItineraryEditService {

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
        // Chuyến đang đi vẫn cho sửa những ngày chưa bắt đầu

        if ("COMPLETED".equals(plan.getStatus())

                || "CANCELLED".equals(plan.getStatus())

                || progress
                .findByItineraryPlanPlanIdOrderByProgressIdAsc(planId)
                .stream()
                .anyMatch(
                        p -> p.getCompletedAt() != null

                                || "COMPLETED".equals(
                                p.getStatus()
                        )

                                || "CANCELLED".equals(
                                p.getStatus()
                        )
                )) {

            throw conflict(
                    "Không thể sửa lịch trình khi chuyến đi đã hoàn thành hoặc đã hủy."
            );
        }

        // BƯỚC 4. Lấy phiên bản lịch trình đang hoạt động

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

        // BƯỚC 5. Lấy toàn bộ ngày và hoạt động

        List<ItineraryDay> itineraryDays = days
                .findByItineraryItineraryIdOrderByDayNumberAsc(
                        active.getItineraryId()
                );

        Map<Long, List<ItineraryItem>> byDay =
                new LinkedHashMap<>();

        Map<Long, ItineraryItem> byId =
                new HashMap<>();

        // Khóa các ngày theo thứ tự nhất quán

        for (ItineraryDay day : itineraryDays) {

            days.lockByDayId(day.getDayId())
                    .orElseThrow(this::notFound);

            List<ItineraryItem> rows =
                    items.findOrderedByDayId(
                            day.getDayId()
                    );

            byDay.put(
                    day.getDayId(),
                    rows
            );

            for (ItineraryItem row : rows) {

                byId.put(
                        row.getItemId(),
                        row
                );
            }
        }

        // BƯỚC 6. Tìm hoạt động cần chỉnh sửa

        ItineraryItem first =
                byId.get(request.itemId());

        if (first == null) {

            throw notFound();
        }

        requirePlanned(first);

        // Lưu thông tin các chặng di chuyển trước khi chỉnh sửa

        Map<Long, String> previousLegs =
                new HashMap<>();

        for (List<ItineraryItem> rows : byDay.values()) {

            ItineraryItem previous = null;

            for (ItineraryItem row : rows) {

                // Chỉ tính những hoạt động có đủ giờ

                if (hasTimeSlot(row)) {

                    previousLegs.put(
                            row.getItemId(),
                            legKey(previous, row)
                    );

                    previous = row;
                }
            }
        }

        Set<Long> changedDays =
                new LinkedHashSet<>();

        changedDays.add(
                first.getDay().getDayId()
        );

        // =================================================
        // TRƯỜNG HỢP 1. HOÁN ĐỔI HAI ĐỊA ĐIỂM
        // =================================================

        if (request.swapWithItemId() != null) {

            if (request.placeId() != null
                    || request.startTime() != null
                    || request.endTime() != null) {

                throw invalid(
                        "Yêu cầu hoán đổi không được kèm thay đổi giờ hoặc địa điểm."
                );
            }

            ItineraryItem second =
                    byId.get(request.swapWithItemId());

            if (second == null) {

                throw notFound();
            }

            if (Objects.equals(
                    first.getItemId(),
                    second.getItemId()
            )) {

                throw invalid(
                        "Hãy chọn hoạt động khác."
                );
            }

            requirePlanned(second);

            requireDestination(
                    first.getPlace(),
                    plan
            );

            requireDestination(
                    second.getPlace(),
                    plan
            );

            // Lưu lại địa điểm, chi phí và ghi chú ban đầu

            Place originalPlace =
                    first.getPlace();

            BigDecimal originalCost =
                    first.getEstimatedCost();

            String originalNotes =
                    first.getNotes();

            // Hoán đổi địa điểm
            // Giữ nguyên khung giờ của từng hoạt động

            first.setPlace(
                    second.getPlace()
            );

            first.setEstimatedCost(
                    second.getEstimatedCost()
            );

            first.setNotes(
                    second.getNotes()
            );

            second.setPlace(originalPlace);

            second.setEstimatedCost(originalCost);

            second.setNotes(originalNotes);

            // Ghi nhận ngày thứ hai bị ảnh hưởng

            changedDays.add(
                    second.getDay().getDayId()
            );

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

            first.setStartTime(
                    request.startTime()
            );

            first.setEndTime(
                    request.endTime()
            );

            Long oldPlaceId =
                    first.getPlace().getPlaceId();

            // Nếu người dùng thay đổi địa điểm

            if (request.placeId() != null

                    && !Objects.equals(
                    oldPlaceId,
                    request.placeId()
            )) {

                Place replacement = places
                        .findById(request.placeId())
                        .orElseThrow(this::notFound);

                requireDestination(
                        replacement,
                        plan
                );

                // Kiểm tra địa điểm bị trùng

                if (byId.values()
                        .stream()
                        .anyMatch(
                                i -> Objects.equals(
                                        i.getPlace().getPlaceId(),
                                        replacement.getPlaceId()
                                )
                        )) {

                    throw conflict(
                            "Địa điểm này đã có trong lịch trình. "
                                    + "Hãy dùng chức năng hoán đổi."
                    );
                }

                // Cập nhật địa điểm mới

                first.setPlace(replacement);

                first.setEstimatedCost(
                        referenceCost(
                                replacement,
                                plan
                        )
                );

                // Xóa ghi chú thuộc địa điểm cũ

                first.setNotes(null);

                // Đồng bộ danh sách địa điểm đã chọn

                if (byId.values()
                        .stream()
                        .noneMatch(
                                i -> Objects.equals(
                                        i.getPlace().getPlaceId(),
                                        oldPlaceId
                                )
                        )) {

                    selected
                            .findByPlanPlanIdAndPlacePlaceId(
                                    planId,
                                    oldPlaceId
                            )
                            .ifPresent(selected::delete);
                }

                // Thêm địa điểm mới vào PlanPlace nếu chưa có

                if (!selected
                        .existsByPlanPlanIdAndPlacePlaceId(
                                planId,
                                replacement.getPlaceId()
                        )) {

                    PlanPlace row = new PlanPlace();

                    row.setPlan(plan);

                    row.setPlace(replacement);

                    row.setPriority(0);

                    row.setSource("USER");

                    selected.save(row);
                }
            }
        }

        // BƯỚC 7. Kiểm tra các ngày bị ảnh hưởng

        for (Long changedDayId : changedDays) {

            if (dayProgress.existsByDayDayIdAndStatusIn(
                    changedDayId,
                    Set.of(
                            "IN_PROGRESS",
                            "COMPLETED"
                    )
            )) {

                throw conflict(
                        "Chỉ được chỉnh sửa các ngày chưa bắt đầu."
                );
            }
        }

        // BƯỚC 8. Tính toán và kiểm tra lại lịch trình

        for (ItineraryDay day : itineraryDays) {

            if (!changedDays.contains(
                    day.getDayId()
            )) {

                continue;
            }

            validateDay(
                    plan,
                    day,
                    byDay.get(day.getDayId()),
                    previousLegs
            );
        }

        // Lưu thay đổi xuống database

        items.flush();
    }

    // =====================================================
    // KIỂM TRA TRẠNG THÁI HOẠT ĐỘNG
    // =====================================================

    private void requirePlanned(
            ItineraryItem item
    ) {

        if (!"PLANNED".equals(item.getStatus())

                || items.countActivityProgressForItem(
                item.getItemId()
        ) > 0) {

            throw conflict(
                    "Hoạt động đã có tiến độ hoặc không ở trạng thái PLANNED."
            );
        }
    }

    // =====================================================
    // KIỂM TRA ĐỊA ĐIỂM CÓ THUỘC CHUYẾN ĐI KHÔNG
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
    // KIỂM TRA VÀ TÍNH LẠI LỊCH TRÌNH TRONG NGÀY
    // =====================================================

    private void validateDay(
            TravelPlan plan,
            ItineraryDay day,
            List<ItineraryItem> rows,
            Map<Long, String> previousLegs
    ) {

        LocalDate date = plan.getStartDate()
                .plusDays(day.getDayNumber() - 1L);

        // Chỉ lấy địa điểm đã có đủ giờ để tính tuyến

        List<Place> placesInDay = rows.stream()
                .filter(ItineraryEditService::hasTimeSlot)
                .map(ItineraryItem::getPlace)
                .toList();

        var matrix = distanceMatrix.build(
                plan,
                placesInDay
        );

        ItineraryItem previous = null;

        long totalTravel = 0;

        boolean incompleteTravel = false;

        int pending = 0;

        for (ItineraryItem item : rows) {

            List<String> warnings =
                    new ArrayList<>();

            // =============================================
            // ĐỊA ĐIỂM CHƯA CÓ KHUNG GIỜ
            // =============================================

            if (!hasTimeSlot(item)) {

                // Xóa dữ liệu di chuyển cũ

                item.setTravelTimeMinutes(null);

                item.setTravelDistanceMeters(null);

                item.setTransportMode(null);

                pending++;

                warnings.add(
                        "Hoạt động chưa có khung giờ phù hợp. "
                                + "Vui lòng điều chỉnh."
                );

                updateNotes(
                        item,
                        warnings
                );

                // Không sử dụng điểm đang chờ
                // làm điểm xuất phát cho chặng tiếp theo

                continue;
            }

            // =============================================
            // KIỂM TRA GIỜ MỞ CỬA
            // =============================================

            checkOpeningHours(
                    item,
                    date,
                    warnings
            );

            // =============================================
            // TÍNH THỜI GIAN VÀ KHOẢNG CÁCH DI CHUYỂN
            // =============================================

            TravelDistanceMatrixService.Leg leg =
                    previous == null

                            ? new TravelDistanceMatrixService.Leg(
                            0,
                            0,
                            false
                    )

                            : matrix.leg(
                            previous.getPlace(),
                            item.getPlace()
                    );

            // Sử dụng Integer để hỗ trợ trường hợp null

            Integer travel = leg.minutes();

            item.setTravelTimeMinutes(travel);

            item.setTravelDistanceMeters(
                    leg.distanceMeters()
            );

            if (travel == null) {

                incompleteTravel = true;

                warnings.add(
                        "Thiếu tọa độ để tính thời gian di chuyển. "
                                + "Hãy kiểm tra lại chặng này."
                );

            } else {

                totalTravel += travel;

                // Cảnh báo chặng di chuyển dài

                if (travel > TravelDistanceMatrixService.FAR_MINUTES) {

                    warnings.add(
                            "Chặng di chuyển dài, khoảng "
                                    + travel
                                    + " phút."
                    );
                }

                // Cảnh báo nếu chỉ có dữ liệu ước lượng

                if (leg.estimated()) {

                    warnings.add(
                            "Thời gian di chuyển chỉ là ước lượng."
                    );
                }
            }

            // =============================================
            // KIỂM TRA TRÙNG THỜI GIAN
            // =============================================

            if (previous != null) {

                long available = ChronoUnit.MINUTES.between(
                        previous.getEndTime(),
                        item.getStartTime()
                );

                if (available < 0) {

                    warnings.add(
                            "Hoạt động bị trùng thời gian với hoạt động trước."
                    );

                } else if (travel != null
                        && available < travel) {

                    warnings.add(
                            "Không đủ thời gian di chuyển. "
                                    + "Cần khoảng "
                                    + travel
                                    + " phút."
                    );
                }
            }

            // Nếu tuyến đường thay đổi
            // thì xóa phương tiện cũ

            if (!Objects.equals(
                    previousLegs.get(item.getItemId()),
                    legKey(previous, item)
            )) {

                item.setTransportMode(null);
            }

            // Cập nhật ghi chú và cảnh báo

            updateNotes(
                    item,
                    warnings
            );

            previous = item;
        }

        // =================================================
        // TỔNG HỢP CẢNH BÁO CỦA NGÀY
        // =================================================

        List<String> dayWarnings =
                new ArrayList<>();

        if (totalTravel >
                TravelDistanceMatrixService.DAILY_TRAVEL_WARNING) {

            String label = incompleteTravel

                    ? "Thời gian di chuyển dự kiến ít nhất "

                    : "Tổng thời gian di chuyển dự kiến ";

            dayWarnings.add(
                    label
                            + totalTravel
                            + " phút. Các địa điểm có thể ở xa nhau."
            );
        }

        // Kiểm tra nhịp độ du lịch

        int preferredCount = switch (
                Objects.toString(
                        plan.getTravelPace(),
                        "BALANCED"
                )
                ) {

            case "RELAXED" -> 3;

            case "PACKED" -> 6;

            default -> 4;
        };

        if (rows.size() > preferredCount) {

            dayWarnings.add(
                    "Số lượng hoạt động vượt quá nhịp độ du lịch đã chọn."
            );
        }

        // Cảnh báo số địa điểm chưa có khung giờ

        if (pending > 0) {

            dayWarnings.add(
                    pending
                            + " hoạt động chưa có khung giờ phù hợp."
            );
        }

        day.setNotes(
                dayWarnings.isEmpty()

                        ? null

                        : String.join(
                        "\n",
                        dayWarnings
                )
        );
    }

    // =====================================================
    // KIỂM TRA GIỜ MỞ CỬA CỦA ĐỊA ĐIỂM
    // =====================================================

    private void checkOpeningHours(
            ItineraryItem item,
            LocalDate date,
            List<String> warnings
    ) {

        List<PlaceOpeningHour> schedule =
                hours.findByPlacePlaceIdOrderByDayOfWeekAsc(
                        item.getPlace().getPlaceId()
                );

        if (schedule.isEmpty()) {

            return;
        }

        PlaceOpeningHour opening = schedule.stream()
                .filter(
                        h -> h.getDayOfWeek() != null

                                && h.getDayOfWeek()
                                == date.getDayOfWeek().getValue()
                )
                .findFirst()
                .orElse(null);

        if (opening == null
                || Boolean.TRUE.equals(
                opening.getIsClosed()
        )) {

            warnings.add(
                    "Địa điểm có thể đóng cửa vào ngày này."
            );

            return;
        }

        LocalTime open =
                opening.getOpenTime();

        LocalTime close =
                opening.getCloseTime();

        boolean overnight =
                open != null
                        && close != null
                        && close.isBefore(open);

        if ((open != null

                && item.getStartTime().isBefore(open))

                || (close != null

                && !overnight

                && item.getEndTime().isAfter(close))) {

            warnings.add(
                    "Khung giờ không phù hợp với giờ mở cửa."
            );
        }
    }

    // =====================================================
    // CẬP NHẬT GHI CHÚ VÀ CẢNH BÁO
    // =====================================================

    private void updateNotes(
            ItineraryItem item,
            List<String> warnings
    ) {

        String marker =
                "[Cảnh báo lịch trình]";

        String notes = Objects.toString(
                item.getNotes(),
                ""
        );

        // Xóa phần cảnh báo hệ thống cũ

        int index = notes.indexOf(marker);

        if (index >= 0) {

            notes = notes.substring(
                    0,
                    index
            );
        }

        notes = notes.trim();

        // Giữ lại ghi chú cá nhân trước phần cảnh báo

        if (!warnings.isEmpty()) {

            String alert =
                    marker
                            + " "
                            + String.join(
                            " ",
                            warnings
                    );

            notes = notes.isBlank()

                    ? alert

                    : notes
                    + "\n"
                    + alert;
        }

        item.setNotes(
                notes.isBlank()
                        ? null
                        : notes
        );
    }

    // =====================================================
    // KIỂM TRA HOẠT ĐỘNG ĐÃ CÓ ĐỦ GIỜ HAY CHƯA
    // =====================================================

    private static boolean hasTimeSlot(
            ItineraryItem item
    ) {

        return item.getStartTime() != null
                && item.getEndTime() != null;
    }

    // =====================================================
    // XÁC ĐỊNH CHẶNG DI CHUYỂN
    // =====================================================

    private String legKey(
            ItineraryItem previous,
            ItineraryItem current
    ) {

        String from = previous == null

                ? "START"

                : previous.getPlace()
                .getPlaceId()
                .toString();

        return from
                + ":"
                + current.getPlace().getPlaceId();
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
                .filter(
                        p -> Objects.equals(
                                plan.getCurrency(),
                                p.getCurrency()
                        )
                                && p.getAmount() != null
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

    private ApiException invalid(String msg) {

        return new ApiException(
                HttpStatus.BAD_REQUEST,
                msg
        );
    }

    private ApiException conflict(String msg) {

        return new ApiException(
                HttpStatus.CONFLICT,
                msg
        );
    }
}