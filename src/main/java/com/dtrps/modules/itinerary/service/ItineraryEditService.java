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

/** Chỉnh sửa thủ công trên lịch trình ACTIVE; không gọi AI hay tạo lại phiên bản. */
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

    public record EditRequest(Long itineraryId, Long itemId, Long placeId,
                              LocalTime startTime, LocalTime endTime, Long swapWithItemId) {}

    @Transactional
    public void edit(Long userId, Long planId, EditRequest request) {
        if (request == null || request.itineraryId() == null || request.itemId() == null) {
            throw invalid("Thiếu mã lịch trình hoặc hoạt động.");
        }
        // Cùng thứ tự khóa với TripProgressService và ItineraryItemService.
        TravelPlan plan = plans.lockById(planId).orElseThrow(this::notFound);
        if (!Objects.equals(plan.getUser().getUserId(), userId)) throw notFound();
        // Khóa theo từng ngày: chỉ chặn cả chuyến khi COMPLETED / CANCELLED;
        // khi chuyến đang IN_PROGRESS vẫn cho sửa các ngày chưa bắt đầu (NOT_STARTED).
        if ("COMPLETED".equals(plan.getStatus()) || "CANCELLED".equals(plan.getStatus()) ||
                progress.findByItineraryPlanPlanIdOrderByProgressIdAsc(planId).stream()
                        .anyMatch(p -> p.getCompletedAt() != null
                                || "COMPLETED".equals(p.getStatus())
                                || "CANCELLED".equals(p.getStatus()))) {
            throw conflict("Không thể sửa lịch trình khi chuyến đi đã hoàn thành hoặc đã hủy.");
        }
        Itinerary active = itineraries.findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(planId, "ACTIVE")
                .orElseThrow(this::notFound);
        if (!Objects.equals(active.getItineraryId(), request.itineraryId())) {
            throw conflict("Lịch trình đã đổi phiên bản. Vui lòng tải lại.");
        }
        List<ItineraryDay> itineraryDays = days.findByItineraryItineraryIdOrderByDayNumberAsc(active.getItineraryId());
        Map<Long, List<ItineraryItem>> byDay = new LinkedHashMap<>();
        Map<Long, ItineraryItem> byId = new HashMap<>();
        // Khóa các ngày theo thứ tự nhất quán sau khi đã khóa plan.
        for (ItineraryDay day : itineraryDays) {
            days.lockByDayId(day.getDayId()).orElseThrow(this::notFound);
            List<ItineraryItem> rows = items.findOrderedByDayId(day.getDayId());
            byDay.put(day.getDayId(), rows);
            for (ItineraryItem row : rows) byId.put(row.getItemId(), row);
        }
        ItineraryItem first = byId.get(request.itemId());
        if (first == null) throw notFound();
        requirePlanned(first);
        Map<Long, String> previousLegs = new HashMap<>();
        for (List<ItineraryItem> rows : byDay.values()) {
            ItineraryItem previous = null;
            for (ItineraryItem row : rows) {
                previousLegs.put(row.getItemId(), legKey(previous, row));
                previous = row;
            }
        }
        Set<Long> changedDays = new LinkedHashSet<>();
        changedDays.add(first.getDay().getDayId());

        if (request.swapWithItemId() != null) {
            if (request.placeId() != null || request.startTime() != null || request.endTime() != null) {
                throw invalid("Yêu cầu hoán đổi không được kèm thay đổi giờ hoặc địa điểm.");
            }
            ItineraryItem second = byId.get(request.swapWithItemId());
            if (second == null) throw notFound();
            if (Objects.equals(first.getItemId(), second.getItemId())) throw invalid("Hãy chọn hoạt động khác.");
            requirePlanned(second);
            requireDestination(first.getPlace(), plan);
            requireDestination(second.getPlace(), plan);
            // Hoán đổi địa điểm, chi phí và ghi chú, giữ khung giờ/vị trí của hai slot.
            Place originalPlace = first.getPlace();
            BigDecimal originalCost = first.getEstimatedCost();
            String originalNotes = first.getNotes();
            first.setPlace(second.getPlace());
            first.setEstimatedCost(second.getEstimatedCost());
            first.setNotes(second.getNotes());
            second.setPlace(originalPlace);
            second.setEstimatedCost(originalCost);
            second.setNotes(originalNotes);
            changedDays.add(second.getDay().getDayId());
        } else {
            if (request.startTime() == null || request.endTime() == null || !request.endTime().isAfter(request.startTime())) {
                throw invalid("Hãy nhập đầy đủ giờ; giờ kết thúc phải sau giờ bắt đầu.");
            }
            first.setStartTime(request.startTime());
            first.setEndTime(request.endTime());
            Long oldPlaceId = first.getPlace().getPlaceId();
            if (request.placeId() != null && !Objects.equals(oldPlaceId, request.placeId())) {
                Place replacement = places.findById(request.placeId()).orElseThrow(this::notFound);
                requireDestination(replacement, plan);
                if (byId.values().stream().anyMatch(i -> Objects.equals(i.getPlace().getPlaceId(), replacement.getPlaceId()))) {
                    throw conflict("Địa điểm này đã có trong lịch trình. Hãy dùng chức năng hoán đổi.");
                }
                first.setPlace(replacement);
                first.setEstimatedCost(referenceCost(replacement, plan));
                first.setNotes(null); // Ghi chú cũ có thể mô tả địa điểm đã thay thế.
                // Đồng bộ danh sách địa điểm được chọn, giữ các lựa chọn khác nguyên vẹn.
                if (byId.values().stream().noneMatch(i -> Objects.equals(i.getPlace().getPlaceId(), oldPlaceId))) {
                    selected.findByPlanPlanIdAndPlacePlaceId(planId, oldPlaceId).ifPresent(selected::delete);
                }
                if (!selected.existsByPlanPlanIdAndPlacePlaceId(planId, replacement.getPlaceId())) {
                    PlanPlace row = new PlanPlace();
                    row.setPlan(plan);
                    row.setPlace(replacement);
                    row.setPriority(0);
                    row.setSource("USER");
                    selected.save(row);
                }
            }
        }
        // Kiểm tra từng ngày bị tác động: ngày đã bắt đầu (IN_PROGRESS) hoặc hoàn thành (COMPLETED) không được sửa.
        for (Long changedDayId : changedDays) {
            if (dayProgress.existsByDayDayIdAndStatusIn(changedDayId, Set.of("IN_PROGRESS", "COMPLETED"))) {
                throw conflict("Chỉ được chỉnh sửa các ngày chưa bắt đầu.");
            }
        }
        // Mọi thay đổi (kể cả plan_places) rollback nếu một ngày không hợp lệ.
        for (ItineraryDay day : itineraryDays) {
            if (!changedDays.contains(day.getDayId())) continue;
            validateDay(plan, day, byDay.get(day.getDayId()), previousLegs);
        }
        items.flush();
    }

    private void requirePlanned(ItineraryItem item) {
        if (!"PLANNED".equals(item.getStatus()) || items.countActivityProgressForItem(item.getItemId()) > 0) {
            throw conflict("Hoạt động đã có tiến độ hoặc không ở trạng thái PLANNED.");
        }
    }

    private void requireDestination(Place place, TravelPlan plan) {
        if (!"ACTIVE".equals(place.getStatus())) throw invalid("Địa điểm chưa hoạt động.");
        if (!plan.includesProvince(place.getProvince())) {
            throw invalid("Địa điểm phải thuộc tỉnh/thành của chuyến đi.");
        }
    }

    private void validateDay(
            TravelPlan plan,
            ItineraryDay day,
            List<ItineraryItem> rows,
            Map<Long, String> previousLegs
    ) {

        LocalDate date = plan.getStartDate()
                .plusDays(day.getDayNumber() - 1L);

        List<Place> placesInDay = rows.stream()
                .map(ItineraryItem::getPlace)
                .toList();

        TravelDistanceMatrixService.Matrix matrix =
                distanceMatrix.build(plan, placesInDay);

        ItineraryItem previous = null;

        long totalTravel = 0;

        List<String> dayWarnings = new ArrayList<>();

        int pending = 0;

        for (ItineraryItem item : rows) {

            Place place = item.getPlace();

            LocalTime start = item.getStartTime();
            LocalTime end = item.getEndTime();

            List<String> warnings = new ArrayList<>();

            if (start == null || end == null) {

                pending++;

                warnings.add(
                        "Hoạt động chưa có khung giờ phù hợp. "
                                + "Vui lòng điều chỉnh."
                );

            } else {

                List<PlaceOpeningHour> schedule =
                        hours.findByPlacePlaceIdOrderByDayOfWeekAsc(
                                place.getPlaceId()
                        );

                if (!schedule.isEmpty()) {

                    PlaceOpeningHour opening = schedule.stream()
                            .filter(h ->
                                    h.getDayOfWeek() != null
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
                                "Địa điểm có thể đóng cửa "
                                        + "vào ngày này."
                        );

                    } else {

                        LocalTime open = opening.getOpenTime();
                        LocalTime close = opening.getCloseTime();

                        boolean overnight =
                                open != null
                                        && close != null
                                        && close.isBefore(open);

                        if ((open != null && start.isBefore(open))
                                || (close != null
                                && !overnight
                                && end.isAfter(close))) {

                            warnings.add(
                                    "Khung giờ không phù hợp "
                                            + "với giờ mở cửa."
                            );
                        }
                    }
                }
            }

            TravelDistanceMatrixService.Leg leg =
                    previous == null
                            ? new TravelDistanceMatrixService.Leg(
                            0, 0, false
                    )
                            : matrix.leg(previous.getPlace(), place);

            int travel = leg.minutes();

            item.setTravelTimeMinutes(travel);
            item.setTravelDistanceMeters(
                    leg.distanceMeters()
            );

            totalTravel += travel;

            if (travel > TravelDistanceMatrixService.FAR_MINUTES) {

                warnings.add(
                        "Chặng di chuyển dài, khoảng "
                                + travel + " phút."
                );
            }

            if (leg.estimated()) {

                warnings.add(
                        "Thời gian di chuyển chỉ là ước lượng."
                );
            }

            if (previous != null
                    && previous.getEndTime() != null
                    && start != null) {

                long available = ChronoUnit.MINUTES.between(
                        previous.getEndTime(),
                        start
                );

                if (available < 0) {

                    warnings.add(
                            "Hoạt động bị trùng thời gian "
                                    + "với hoạt động trước."
                    );

                } else if (available < travel) {

                    warnings.add(
                            "Không đủ thời gian di chuyển. "
                                    + "Cần khoảng " + travel + " phút."
                    );
                }
            }

            // Xóa cảnh báo hệ thống cũ,
            // nhưng cố gắng giữ lại ghi chú khác.

            String existingNotes = item.getNotes();

            if (existingNotes != null) {

                existingNotes = existingNotes
                        .split("\\[Cảnh báo lịch trình\\]", 2)[0]
                        .trim();
            }

            String warningText = warnings.isEmpty()
                    ? ""
                    : "[Cảnh báo lịch trình] "
                    + String.join(" ", warnings);

            String combined = existingNotes == null
                    || existingNotes.isBlank()
                    ? warningText
                    : existingNotes
                    + (warningText.isBlank()
                    ? ""
                    : "\n" + warningText);

            item.setNotes(
                    combined.isBlank() ? null : combined
            );

            // Giữ logic kiểm tra thay đổi tuyến đường cũ.

            if (!Objects.equals(
                    previousLegs.get(item.getItemId()),
                    legKey(previous, item)
            )) {

                item.setTransportMode(null);
            }

            previous = item;
        }

        if (totalTravel > TravelDistanceMatrixService
                .DAILY_TRAVEL_WARNING) {

            dayWarnings.add(
                    "Tổng thời gian di chuyển dự kiến "
                            + totalTravel + " phút. "
                            + "Các địa điểm có thể ở xa nhau."
            );
        }

        int preferredCount = switch (
                plan.getTravelPace() == null
                        ? "BALANCED"
                        : plan.getTravelPace()
                ) {
            case "RELAXED" -> 3;
            case "PACKED" -> 6;
            default -> 4;
        };

        if (rows.size() > preferredCount) {

            dayWarnings.add(
                    "Số lượng hoạt động vượt quá "
                            + "nhịp độ du lịch đã chọn."
            );
        }

        if (pending > 0) {

            dayWarnings.add(
                    pending + " hoạt động chưa có khung giờ "
                            + "phù hợp."
            );
        }

        day.setNotes(
                dayWarnings.isEmpty()
                        ? null
                        : String.join("\n", dayWarnings)
        );
    }

    private String legKey(ItineraryItem previous, ItineraryItem current) {
        return (previous == null ? "START" : previous.getPlace().getPlaceId().toString()) + ":" + current.getPlace().getPlaceId();
    }



    private BigDecimal referenceCost(Place place, TravelPlan plan) {
        PlacePrice fee = prices.findByPlacePlaceIdOrderByPriceIdAsc(place.getPlaceId()).stream()
                .filter(p -> Objects.equals(plan.getCurrency(), p.getCurrency()) && p.getAmount() != null)
                .min(Comparator.comparing(PlacePrice::getAmount)).orElse(null);
        if (fee == null) return null;
        String type = Objects.toString(fee.getPriceType(), "").toUpperCase(Locale.ROOT);
        return type.contains("TICKET") || type.contains("MEAL") || type.contains("PERSON")
                ? fee.getAmount().multiply(BigDecimal.valueOf(plan.getGroupSize() == null ? 1 : plan.getGroupSize()))
                : fee.getAmount();
    }

    private ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch trình hoặc hoạt động."); }
    private ApiException invalid(String msg) { return new ApiException(HttpStatus.BAD_REQUEST, msg); }
    private ApiException conflict(String msg) { return new ApiException(HttpStatus.CONFLICT, msg); }
}
