package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.ItineraryItemDtos.*;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.itinerary.service.ItineraryEditService.DayRows;
import com.dtrps.modules.itinerary.service.ItineraryEditService.Route;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.TransportMode;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.poi.repository.TransportModeRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ItineraryItemService {

    private static final Set<String> STATUSES =
            Set.of(
                    "PLANNED",
                    "COMPLETED",
                    "SKIPPED",
                    "CANCELLED"
            );

    private final ItineraryDayRepository days;
    private final ItineraryItemRepository items;
    private final TravelPlanRepository plans;
    private final ItineraryRepository itineraries;
    private final TripProgressRepository progress;
    private final PlaceRepository places;
    private final TransportModeRepository modes;
    private final ItineraryEditService edits;

    public ItineraryItemService(
            ItineraryDayRepository days,
            ItineraryItemRepository items,
            TravelPlanRepository plans,
            ItineraryRepository itineraries,
            TripProgressRepository progress,
            PlaceRepository places,
            TransportModeRepository modes,
            ItineraryEditService edits
    ) {
        this.days = days;
        this.items = items;
        this.plans = plans;
        this.itineraries = itineraries;
        this.progress = progress;
        this.places = places;
        this.modes = modes;
        this.edits = edits;
    }

    // Lưu trạng thái lịch trình trước khi chỉnh sửa.
    private record Change(
            TravelPlan plan,
            List<DayRows> trip,
            DayRows target,
            Map<Long, Route> before
    ) {
        List<ItineraryItem> rows() {
            return target.rows();
        }
    }

    // =====================================================
    // 1. LẤY DANH SÁCH HOẠT ĐỘNG TRONG NGÀY
    // =====================================================

    @Transactional(readOnly = true)
    public List<ItemResponse> list(
            Long userId,
            Long dayId
    ) {
        ItineraryDay day = days.findById(dayId)
                .orElseThrow(this::missingDay);

        checkOwner(
                userId,
                day.getItinerary().getPlan()
        );

        return items.findOrderedByDayId(dayId)
                .stream()
                .map(this::response)
                .toList();
    }

    // =====================================================
    // 2. THÊM HOẠT ĐỘNG
    // =====================================================

    @Transactional
    public ItemResponse create(
            Long userId,
            Long dayId,
            CreateRequest request
    ) {
        Change change = prepare(userId, dayId);

        validateTimes(
                request.startTime(),
                request.endTime()
        );

        int max = maxOrder(change.rows());

        if (max == Integer.MAX_VALUE) {
            throw conflict(
                    "Không thể thêm hoạt động vì thứ tự đã đạt giới hạn."
            );
        }

        ItineraryItem item = new ItineraryItem();

        item.setDay(change.target().day());

        item.setPlace(
                requirePlace(
                        change.plan(),
                        request.placeId()
                )
        );

        item.setItemOrder(max + 1);
        item.setStartTime(request.startTime());
        item.setEndTime(request.endTime());
        item.setEstimatedCost(request.estimatedCost());
        item.setNotes(request.notes());
        item.setStatus("PLANNED");

        TransportMode mode = findMode(
                request.transportModeId()
        );

        ItineraryItem saved = items.saveAndFlush(item);

        change.rows().add(saved);

        // Đồng bộ địa điểm mới với danh sách đã chọn.
        syncSelection(
                change,
                null,
                saved.getPlace()
        );

        // Có giờ thì sắp xếp theo giờ.
        // Chưa có giờ thì giữ ở cuối danh sách.
        return finish(
                change,
                saved,
                mode,
                request.startTime() != null
        );
    }

    // =====================================================
    // 3. CẬP NHẬT HOẠT ĐỘNG
    // =====================================================

    @Transactional
    public ItemResponse update(
            Long userId,
            Long dayId,
            Long itemId,
            UpdateRequest request
    ) {
        Change change = prepare(userId, dayId);

        ItineraryItem item = requireItem(
                change,
                itemId
        );

        validateTimes(
                request.startTime(),
                request.endTime()
        );

        String status = request.status() == null
                ? item.getStatus()
                : request.status();

        if (!STATUSES.contains(status)) {
            throw invalid(
                    "Trạng thái hoạt động không hợp lệ."
            );
        }

        // Lưu địa điểm trước khi chỉnh sửa.
        Long oldPlaceId = selectedPlaceId(item);

        boolean timeChanged =
                !Objects.equals(
                        item.getStartTime(),
                        request.startTime()
                )
                        || !Objects.equals(
                        item.getEndTime(),
                        request.endTime()
                );

        boolean sort = "PLANNED".equals(status)
                && (
                timeChanged
                        || !status.equals(item.getStatus())
        );

        // Kiểm tra khi thay đổi địa điểm.
        if (request.placeId() != null) {

            Place place = requirePlace(
                    change.plan(),
                    request.placeId()
            );

            if (!place.getPlaceId().equals(
                    item.getPlace().getPlaceId()
            )) {

                item.setPlace(place);

                // Cho phép kiểm tra lại thời tiết
                // của địa điểm mới.
                item.setWeatherNotifiedDate(null);
            }
        }

        TransportMode mode = findMode(
                request.transportModeId()
        );

        item.setStartTime(request.startTime());
        item.setEndTime(request.endTime());
        item.setEstimatedCost(request.estimatedCost());
        item.setStatus(status);

        // Xác định địa điểm sau khi cập nhật.
        Long newPlaceId = selectedPlaceId(item);

        // Đồng bộ khi thay đổi địa điểm,
        // hủy hoạt động hoặc khôi phục hoạt động.
        if (!Objects.equals(oldPlaceId, newPlaceId)) {

            syncSelection(
                    change,
                    oldPlaceId,
                    newPlaceId == null
                            ? null
                            : item.getPlace()
            );
        }

        // Giữ ghi chú cũ nếu request không gửi ghi chú.
        if (request.notes() != null) {
            item.setNotes(request.notes());
        }

        // Chỉ hoạt động PLANNED được tính lại
        // trong edits.refresh().
        if (!"PLANNED".equals(status)) {

            item.setTravelTimeMinutes(null);
            item.setTravelDistanceMeters(null);

            String notes = Objects.toString(
                            item.getNotes(),
                            ""
                    )
                    .lines()
                    .filter(line ->
                            !line.startsWith(
                                    "[Cảnh báo lịch trình]"
                            )
                    )
                    .collect(Collectors.joining("\n"));

            item.setNotes(
                    notes.isBlank()
                            ? null
                            : notes
            );
        }

        return finish(
                change,
                item,
                mode,
                sort
        );
    }

    // =====================================================
    // 4. XÓA HOẠT ĐỘNG
    // =====================================================

    @Transactional
    public void delete(
            Long userId,
            Long dayId,
            Long itemId
    ) {
        Change change = prepare(userId, dayId);

        ItineraryItem item = requireItem(
                change,
                itemId
        );

        // Xóa khỏi danh sách hoạt động hiện tại.
        change.rows().remove(item);

        // Kiểm tra toàn bộ chuyến đi trước khi
        // xóa địa điểm khỏi danh sách đã chọn.
        syncSelection(
                change,
                selectedPlaceId(item),
                null
        );

        items.delete(item);

        items.flush();

        // Đánh lại thứ tự hoạt động còn lại.
        renumber(change.rows());

        // Tính lại khoảng cách, thời gian và cảnh báo.
        refresh(change, false);
    }

    // =====================================================
    // 5. KÉO THẢ VÀ SẮP XẾP LẠI HOẠT ĐỘNG
    // =====================================================

    @Transactional
    public List<ItemResponse> reorder(
            Long userId,
            Long dayId,
            ReorderRequest request
    ) {
        Change change = prepare(userId, dayId);

        List<ItineraryItem> rows = change.rows();

        List<Long> ids = request.itemIds();

        if (ids == null || ids.size() != rows.size()) {
            throw invalid(
                    "Cần gửi đủ ID hoạt động của ngày này."
            );
        }

        Map<Long, ItineraryItem> byId = new HashMap<>();

        for (ItineraryItem item : rows) {

            byId.put(
                    item.getItemId(),
                    item
            );
        }

        List<ItineraryItem> ordered = new ArrayList<>();

        for (Long id : ids) {

            ItineraryItem item = byId.remove(id);

            if (item == null) {

                throw invalid(
                        "ID hoạt động bị trùng hoặc không thuộc ngày này."
                );
            }

            ordered.add(item);
        }

        rows.clear();

        rows.addAll(ordered);

        renumber(rows);

        // Giữ thứ tự kéo thả của người dùng.
        // Nếu thời gian bất hợp lý thì phát cảnh báo.
        refresh(change, false);

        return rows.stream()
                .map(this::response)
                .toList();
    }

    // =====================================================
    // 6. CHUẨN BỊ DỮ LIỆU TRƯỚC KHI CHỈNH SỬA
    // =====================================================

    private Change prepare(
            Long userId,
            Long dayId
    ) {
        ItineraryDay day = days.findById(dayId)
                .orElseThrow(this::missingDay);

        Long planId = day.getItinerary()
                .getPlan()
                .getPlanId();

        // Khóa kế hoạch trước khi khóa các ngày.
        TravelPlan plan = plans.lockById(planId)
                .orElseThrow(this::missingDay);

        checkOwner(userId, plan);

        // Kiểm tra phiên bản lịch trình ACTIVE mới nhất.
        var active = itineraries
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        planId,
                        "ACTIVE"
                )
                .orElseThrow(() -> conflict(
                        "Không có lịch trình đang hoạt động."
                ));

        if (!active.getItineraryId().equals(
                day.getItinerary().getItineraryId()
        )) {

            throw conflict(
                    "Lịch trình đã đổi phiên bản. Vui lòng tải lại."
            );
        }

        // Kiểm tra trạng thái chuyến đi.
        if (finished(plan.getStatus())

                || progress
                .findByItineraryPlanPlanIdOrderByProgressIdAsc(
                        planId
                )
                .stream()
                .anyMatch(p ->
                        p.getCompletedAt() != null
                                || finished(p.getStatus())
                )) {

            throw conflict(
                    "Chuyến đi đã hoàn thành hoặc đã hủy."
            );
        }

        // Lấy toàn bộ các ngày để kiểm tra việc di chuyển
        // lặp lại giữa những khu vực xa nhau.
        List<DayRows> trip = edits.loadDays(
                active.getItineraryId()
        );

        DayRows target = trip.stream()
                .filter(d ->
                        dayId.equals(
                                d.day().getDayId()
                        )
                )
                .findFirst()
                .orElseThrow(this::missingDay);

        // Chặn chỉnh sửa ngày đã bắt đầu hoặc hoàn thành.
        if (target.locked()) {

            throw conflict(
                    "Ngày này đang diễn ra hoặc đã hoàn thành."
            );
        }

        return new Change(
                plan,
                trip,
                target,
                edits.previousRoutes(trip)
        );
    }

    // =====================================================
    // 7. ĐỒNG BỘ DANH SÁCH ĐỊA ĐIỂM ĐÃ CHỌN
    // =====================================================

    private static Long selectedPlaceId(
            ItineraryItem item
    ) {
        return "CANCELLED".equals(item.getStatus())
                ? null
                : item.getPlace().getPlaceId();
    }

    private void syncSelection(
            Change change,
            Long oldId,
            Place added
    ) {
        // Lấy tất cả hoạt động của toàn bộ chuyến đi.
        List<ItineraryItem> all = change.trip()
                .stream()
                .flatMap(day -> day.rows().stream())
                .toList();

        // Dùng chung logic đồng bộ với ItineraryEditService.
        edits.syncSelection(
                change.plan(),
                oldId,
                added,
                all
        );
    }

    // =====================================================
    // 8. TÍNH LẠI LỊCH TRÌNH VÀ CẢNH BÁO
    // =====================================================

    private void refresh(
            Change change,
            boolean sortByTime
    ) {
        Long dayId = change.target()
                .day()
                .getDayId();

        edits.refresh(
                change.plan(),
                change.trip(),
                Set.of(dayId),
                change.before(),
                sortByTime
        );
    }

    // =====================================================
    // 9. HOÀN TẤT THÊM HOẶC SỬA HOẠT ĐỘNG
    // =====================================================

    private ItemResponse finish(
            Change change,
            ItineraryItem item,
            TransportMode mode,
            boolean sort
    ) {
        // Backend tính lại thời gian di chuyển theo tuyến mới.
        refresh(change, sort);

        // Kiểm tra có hoạt động đứng trước hay không.
        boolean hasPrevious = timed(item)
                && change.rows()
                .stream()
                .anyMatch(other ->
                        timed(other)
                                && other.getItemOrder()
                                < item.getItemOrder()
                );

        // Hoạt động đầu ngày không có chặng di chuyển
        // từ một hoạt động tham quan trước đó.
        item.setTransportMode(
                hasPrevious
                        ? mode
                        : null
        );

        return response(item);
    }

    // =====================================================
    // 10. KIỂM TRA HOẠT ĐỘNG ĐÃ CÓ GIỜ
    // =====================================================

    private boolean timed(ItineraryItem item) {

        return "PLANNED".equals(item.getStatus())
                && item.getStartTime() != null
                && item.getEndTime() != null;
    }

    // =====================================================
    // 11. LẤY THỨ TỰ LỚN NHẤT
    // =====================================================

    private int maxOrder(List<ItineraryItem> rows) {

        return rows.stream()
                .mapToInt(ItineraryItem::getItemOrder)
                .max()
                .orElse(0);
    }

    // =====================================================
    // 12. ĐÁNH LẠI THỨ TỰ HOẠT ĐỘNG
    // =====================================================

    private void renumber(List<ItineraryItem> rows) {

        boolean changed = false;

        for (int i = 0; i < rows.size(); i++) {

            if (rows.get(i).getItemOrder() != i + 1) {

                changed = true;

                break;
            }
        }

        if (!changed) {
            return;
        }

        int max = maxOrder(rows);

        if ((long) max + rows.size() > Integer.MAX_VALUE) {

            throw conflict(
                    "Không thể đánh lại số thứ tự hoạt động."
            );
        }

        // Giai đoạn 1. Đưa về thứ tự tạm.
        // Tránh vi phạm UNIQUE(day_id, item_order).
        for (int i = 0; i < rows.size(); i++) {

            rows.get(i).setItemOrder(
                    max + i + 1
            );
        }

        items.flush();

        // Giai đoạn 2. Đưa về thứ tự chính thức.
        for (int i = 0; i < rows.size(); i++) {

            rows.get(i).setItemOrder(i + 1);
        }

        items.flush();
    }

    // =====================================================
    // 13. KIỂM TRA HOẠT ĐỘNG
    // =====================================================

    private ItineraryItem requireItem(
            Change change,
            Long itemId
    ) {
        ItineraryItem item = change.rows()
                .stream()
                .filter(i ->
                        Objects.equals(
                                i.getItemId(),
                                itemId
                        )
                )
                .findFirst()
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Không tìm thấy hoạt động trong ngày này."
                ));

        if (items.countActivityProgressForItem(itemId) > 0) {

            throw conflict(
                    "Hoạt động đã có dữ liệu theo dõi tiến độ."
            );
        }

        return item;
    }

    // =====================================================
    // 14. KIỂM TRA ĐỊA ĐIỂM
    // =====================================================

    private Place requirePlace(
            TravelPlan plan,
            Long placeId
    ) {
        if (placeId == null) {

            throw invalid(
                    "Vui lòng chọn địa điểm."
            );
        }

        Place place = places.findById(placeId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Không tìm thấy địa điểm."
                ));

        if (!"ACTIVE".equals(place.getStatus())) {

            throw invalid(
                    "Địa điểm chưa hoạt động."
            );
        }

        // Kiểm tra địa điểm thuộc phạm vi chuyến đi.
        if (!plan.includesProvince(place.getProvince())) {

            throw invalid(
                    "Địa điểm phải thuộc tỉnh/thành của chuyến đi."
            );
        }

        return place;
    }

    // =====================================================
    // 15. KIỂM TRA PHƯƠNG TIỆN
    // =====================================================

    private TransportMode findMode(Long id) {

        if (id == null) {
            return null;
        }

        return modes.findById(id)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Không tìm thấy phương tiện."
                ));
    }

    // =====================================================
    // 16. KIỂM TRA THỜI GIAN
    // =====================================================

    private void validateTimes(
            LocalTime start,
            LocalTime end
    ) {
        // Cho phép hoạt động chưa xếp được giờ
        // nhưng phải để trống cả hai giá trị.
        if ((start == null) != (end == null)) {

            throw invalid(
                    "Hãy nhập đủ giờ bắt đầu và kết thúc hoặc để trống cả hai."
            );
        }

        if (start != null && !end.isAfter(start)) {

            throw invalid(
                    "Giờ kết thúc phải sau giờ bắt đầu."
            );
        }
    }

    // =====================================================
    // 17. KIỂM TRA TRẠNG THÁI CHUYẾN ĐI
    // =====================================================

    private boolean finished(String status) {

        return "COMPLETED".equals(status)
                || "CANCELLED".equals(status);
    }

    // =====================================================
    // 18. KIỂM TRA QUYỀN SỞ HỮU
    // =====================================================

    private void checkOwner(
            Long userId,
            TravelPlan plan
    ) {
        if (userId == null
                || !userId.equals(
                plan.getUser().getUserId()
        )) {

            throw missingDay();
        }
    }

    // =====================================================
    // 19. XỬ LÝ NGOẠI LỆ
    // =====================================================

    private ApiException missingDay() {

        return new ApiException(
                HttpStatus.NOT_FOUND,
                "Không tìm thấy ngày trong lịch trình."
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

    // =====================================================
    // 20. CHUYỂN ENTITY THÀNH RESPONSE
    // =====================================================

    private ItemResponse response(ItineraryItem item) {

        TransportMode mode = item.getTransportMode();

        return new ItemResponse(
                item.getItemId(),
                item.getDay().getDayId(),
                item.getItemOrder(),

                item.getPlace().getPlaceId(),
                item.getPlace().getName(),

                item.getStartTime(),
                item.getEndTime(),
                item.getEstimatedCost(),

                mode == null
                        ? null
                        : mode.getTransportModeId(),

                mode == null
                        ? null
                        : mode.getName(),

                item.getTravelTimeMinutes(),
                item.getNotes(),
                item.getStatus()
        );
    }
}