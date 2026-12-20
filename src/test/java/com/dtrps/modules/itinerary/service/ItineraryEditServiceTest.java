package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.ItineraryDtos;
import com.dtrps.modules.itinerary.dto.ItineraryItemDtos.*;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.itinerary.service.ItineraryEditService.EditRequest;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.entity.Province;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.poi.repository.TransportModeRepository;
import com.dtrps.modules.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ItineraryEditServiceTest {

    private static final String CROSS = "chặng dài giữa khu vực";

    private final TravelPlanRepository plans =
            mock(TravelPlanRepository.class);

    private final ItineraryRepository itineraries =
            mock(ItineraryRepository.class);

    private final ItineraryDayRepository days =
            mock(ItineraryDayRepository.class);

    private final ItineraryItemRepository items =
            mock(ItineraryItemRepository.class);

    private final TripProgressRepository progress =
            mock(TripProgressRepository.class);

    private final TripDayProgressRepository dayProgress =
            mock(TripDayProgressRepository.class);

    private final PlanPlaceRepository selected =
            mock(PlanPlaceRepository.class);

    private final PlaceRepository places =
            mock(PlaceRepository.class);

    private final PlaceOpeningHourRepository hours =
            mock(PlaceOpeningHourRepository.class);

    private final PlacePriceRepository prices =
            mock(PlacePriceRepository.class);

    // Dùng bộ ước lượng từ tọa độ, không gửi yêu cầu đến Goong.
    private final TravelDistanceMatrixService matrix =
            new TravelDistanceMatrixService(null);

    private final ItineraryEditService service =
            new ItineraryEditService(
                    plans,
                    itineraries,
                    days,
                    items,
                    progress,
                    dayProgress,
                    selected,
                    places,
                    hours,
                    prices,
                    matrix
            );

    private final ItineraryItemService itemService =
            new ItineraryItemService(
                    days,
                    items,
                    plans,
                    itineraries,
                    progress,
                    places,
                    mock(TransportModeRepository.class),
                    service
            );

    private final TravelPlan plan = new TravelPlan();

    private final Itinerary itinerary = new Itinerary();

    private final Province province = new Province();

    private final ItineraryDay day = new ItineraryDay();

    private final Map<Long, PlanPlace> chosen =
            new LinkedHashMap<>();

    // =====================================================
    // 1. CHUẨN BỊ DỮ LIỆU KIỂM THỬ
    // =====================================================

    @BeforeEach
    void prepareDay() {
        var user = new User();

        user.setUserId(1L);

        province.setCode("hanoi");
        province.setName("Hà Nội");

        plan.setPlanId(2L);
        plan.setUser(user);
        plan.setDestination("hanoi");
        plan.setStartDate(LocalDate.of(2026, 12, 1));
        plan.setEndDate(plan.getStartDate());
        plan.setTravelPace("BALANCED");

        itinerary.setItineraryId(3L);
        itinerary.setPlan(plan);
        itinerary.setStatus("ACTIVE");

        day.setDayId(4L);
        day.setDayNumber(1);
        day.setItinerary(itinerary);

        when(plans.lockById(2L))
                .thenReturn(Optional.of(plan));

        when(itineraries
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        2L,
                        "ACTIVE"
                ))
                .thenReturn(Optional.of(itinerary));

        when(days.findByItineraryItineraryIdOrderByDayNumberAsc(3L))
                .thenReturn(List.of(day));

        when(days.findById(4L))
                .thenReturn(Optional.of(day));

        when(days.lockByDayId(4L))
                .thenReturn(Optional.of(day));

        when(items.saveAndFlush(any(ItineraryItem.class)))
                .thenAnswer(call -> {

                    ItineraryItem saved = call.getArgument(0);

                    saved.setItemId(100L);

                    return saved;
                });
    }

    // =====================================================
    // 2. TẠO ĐỊA ĐIỂM VÀ HOẠT ĐỘNG GIẢ LẬP
    // =====================================================

    private ItineraryItem stop(
            long id,
            Integer startHour
    ) {
        var place = new Place();

        place.setPlaceId(id);
        place.setName("Điểm " + id);
        place.setStatus("ACTIVE");
        place.setProvince(province);
        place.setLatitude(21.0 + id * 0.001);
        place.setLongitude(105.85);

        when(places.findById(id))
                .thenReturn(Optional.of(place));

        var item = new ItineraryItem();

        item.setItemId(id);
        item.setPlace(place);
        item.setStatus("PLANNED");

        if (startHour != null) {

            item.setStartTime(
                    LocalTime.of(startHour, 0)
            );

            item.setEndTime(
                    item.getStartTime().plusHours(1)
            );
        }

        return item;
    }

    // =====================================================
    // 3. GÁN HOẠT ĐỘNG VÀO NGÀY
    // =====================================================

    private void setRows(
            ItineraryDay target,
            ItineraryItem... rows
    ) {
        for (int i = 0; i < rows.length; i++) {

            rows[i].setDay(target);

            rows[i].setItemOrder(i + 1);
        }

        when(items.findOrderedByDayId(target.getDayId()))
                .thenAnswer(call ->
                        Arrays.stream(rows)
                                .sorted(
                                        Comparator.comparing(
                                                ItineraryItem::getItemOrder
                                        )
                                )
                                .toList()
                );
    }

    // =====================================================
    // 4. TẠO NGÀY THỨ HAI
    // =====================================================

    private void secondDay(ItineraryItem... rows) {
        var second = new ItineraryDay();

        second.setDayId(5L);
        second.setDayNumber(2);
        second.setItinerary(itinerary);

        plan.setEndDate(
                plan.getStartDate().plusDays(1)
        );

        when(days.findByItineraryItineraryIdOrderByDayNumberAsc(3L))
                .thenReturn(List.of(day, second));

        when(days.findById(5L))
                .thenReturn(Optional.of(second));

        when(days.lockByDayId(5L))
                .thenReturn(Optional.of(second));

        setRows(second, rows);
    }

    // =====================================================
    // 5. CHỈNH SỬA GIỜ
    // =====================================================

    private void editTime(
            long id,
            int hour,
            int minute
    ) {
        LocalTime start = LocalTime.of(hour, minute);

        service.edit(
                1L,
                2L,
                new EditRequest(
                        3L,
                        id,
                        null,
                        start,
                        start.plusHours(1),
                        null
                )
        );
    }

    // =====================================================
    // 6. HOÁN ĐỔI HAI ĐỊA ĐIỂM
    // =====================================================

    private void swap(long first, long second) {

        service.edit(
                1L,
                2L,
                new EditRequest(
                        3L,
                        first,
                        null,
                        null,
                        null,
                        second
                )
        );
    }

    // =====================================================
    // 7. THAY ĐỔI TRẠNG THÁI HOẠT ĐỘNG
    // =====================================================

    private ItemResponse changeStatus(
            ItineraryItem item,
            String status
    ) {
        return itemService.update(
                1L,
                4L,
                item.getItemId(),
                new UpdateRequest(
                        null,
                        item.getStartTime(),
                        item.getEndTime(),
                        null,
                        null,
                        null,
                        null,
                        status
                )
        );
    }

    // =====================================================
    // 8. GIẢ LẬP GIỜ MỞ CỬA
    // =====================================================

    private PlaceOpeningHour openOn(
            long placeId,
            LocalDate date
    ) {
        var window = new PlaceOpeningHour();

        window.setDayOfWeek(
                (short) date.getDayOfWeek().getValue()
        );

        window.setOpenTime(LocalTime.of(8, 0));

        window.setCloseTime(LocalTime.of(18, 0));

        window.setIsClosed(false);

        when(hours.findByPlacePlaceIdOrderByDayOfWeekAsc(placeId))
                .thenReturn(List.of(window));

        return window;
    }

    // =====================================================
    // 9. MÔ PHỎNG BẢNG PLAN_PLACES
    // =====================================================

    private void select(ItineraryItem... rows) {

        for (var item : rows) {

            var row = new PlanPlace();

            row.setPlan(plan);
            row.setPlace(item.getPlace());
            row.setPriority(7);

            chosen.put(
                    item.getPlace().getPlaceId(),
                    row
            );
        }

        when(selected.findByPlanPlanIdAndPlacePlaceId(
                eq(2L),
                anyLong()
        )).thenAnswer(call ->
                Optional.ofNullable(
                        chosen.get(call.getArgument(1))
                )
        );

        when(selected.existsByPlanPlanIdAndPlacePlaceId(
                eq(2L),
                anyLong()
        )).thenAnswer(call ->
                chosen.containsKey(
                        call.getArgument(1)
                )
        );

        when(selected
                .findByPlanPlanIdOrderByPriorityDescPlanPlaceIdAsc(2L))
                .thenAnswer(call ->
                        new ArrayList<>(chosen.values())
                );

        when(selected.save(any(PlanPlace.class)))
                .thenAnswer(call -> {

                    PlanPlace row = call.getArgument(0);

                    assertThat(row.getPlan())
                            .isSameAs(plan);

                    assertThat(
                            chosen.putIfAbsent(
                                    row.getPlace().getPlaceId(),
                                    row
                            )
                    ).isNull();

                    return row;
                });

        doAnswer(call -> {

            PlanPlace row = call.getArgument(0);

            assertThat(
                    chosen.remove(
                            row.getPlace().getPlaceId()
                    )
            ).isSameAs(row);

            return null;

        }).when(selected).delete(any(PlanPlace.class));
    }

    // =====================================================
    // 10. MÔ PHỎNG TẠO LẠI LỊCH TRÌNH
    // =====================================================

    private List<Long> regenerate() {

        when(itineraries.saveAndFlush(any(Itinerary.class)))
                .thenAnswer(call -> {

                    Itinerary saved = call.getArgument(0);

                    saved.setItineraryId(30L);

                    return saved;
                });

        when(days.saveAllAndFlush(anyList()))
                .thenAnswer(call -> {

                    List<ItineraryDay> saved =
                            call.getArgument(0);

                    saved.forEach(d ->
                            d.setDayId(
                                    40L + d.getDayNumber()
                            )
                    );

                    return saved;
                });

        var written = new ArrayList<ItineraryItem>();

        when(items.saveAllAndFlush(anyList()))
                .thenAnswer(call -> {

                    List<ItineraryItem> saved =
                            call.getArgument(0);

                    written.addAll(saved);

                    return saved;
                });

        var generator = new ItineraryService(
                plans,
                itineraries,
                days,
                selected,
                items,
                new ItinerarySchedulingService(
                        hours,
                        prices,
                        matrix
                ),
                progress
        );

        generator.create(
                1L,
                2L,
                new ItineraryDtos.CreateRequest(
                        "Hà Nội",
                        null
                )
        );

        return written.stream()
                .map(i -> i.getPlace().getPlaceId())
                .toList();
    }

    // =====================================================
    // TEST 01
    // =====================================================

    @Test
    @DisplayName("Điểm chưa có giờ được đưa xuống cuối và xóa dữ liệu di chuyển cũ")
    void editsSkipUnscheduledRowsAndClearTheirStaleTravel() {

        var first = stop(10, 9);

        var pending = stop(11, null);

        var last = stop(12, 12);

        pending.getPlace().setLatitude(null);

        pending.setTravelTimeMinutes(90);

        pending.setTravelDistanceMeters(12000L);

        setRows(day, first, pending, last);

        editTime(12, 13, 0);

        assertThat(pending.getItemOrder())
                .isEqualTo(3);

        assertThat(pending.getTravelTimeMinutes())
                .isNull();

        assertThat(pending.getTravelDistanceMeters())
                .isNull();

        assertThat(day.getNotes())
                .contains("1 hoạt động chưa có khung giờ")
                .doesNotContain("180 phút");

        assertThat(last.getTravelTimeMinutes())
                .isEqualTo(5);

        assertThat(last.getTravelDistanceMeters())
                .isPositive();
    }

    // =====================================================
    // TEST 02
    // =====================================================

    @Test
    @DisplayName("Gán giờ cho điểm thiếu tọa độ không tạo ra chặng giả 90 phút")
    void assigningTimeToUnknownPlaceDoesNotRecreateFakeMinutes() {

        var pending = stop(11, null);

        pending.getPlace().setLongitude(null);

        pending.setNotes(
                "Ghi chú riêng\n[Cảnh báo lịch trình] Chưa có giờ"
        );

        setRows(
                day,
                stop(10, 9),
                pending
        );

        editTime(11, 13, 0);

        assertThat(pending.getStartTime())
                .isEqualTo(LocalTime.of(13, 0));

        assertThat(pending.getEndTime())
                .isEqualTo(LocalTime.of(14, 0));

        assertThat(pending.getTravelTimeMinutes())
                .isNull();

        assertThat(pending.getTravelDistanceMeters())
                .isNull();

        assertThat(pending.getNotes())
                .contains(
                        "Ghi chú riêng",
                        "Thiếu tọa độ"
                )
                .doesNotContain(
                        "90 phút",
                        "Chưa có giờ"
                );

        assertThat(day.getNotes()).isNull();
    }

    // =====================================================
    // TEST 03
    // =====================================================

    @Test
    @DisplayName("Cảnh báo đúng hai ngày và bỏ qua điểm chưa có giờ khi hoán đổi")
    void bothDaysAreWarnedAndSwappingTheCrossingsClearsTheWarnings() {

        var a1 = stop(1, 9);
        var a2 = stop(3, 9);

        var b1 = stop(6, 13);
        var b2 = stop(9, 13);

        a1.getPlace().setLatitude(21.0);
        a2.getPlace().setLatitude(21.09);

        b1.getPlace().setLatitude(21.30);
        b2.getPlace().setLatitude(21.39);

        b2.setNotes("Giữ ghi chú này");

        var pending = stop(10, null);

        setRows(day, a1, b1, pending);

        secondDay(a2, b2);

        editTime(6, 13, 0);

        assertThat(b1.getNotes())
                .contains(
                        CROSS,
                        "vào các ngày 1, 2"
                );

        assertThat(b2.getNotes())
                .contains(
                        CROSS,
                        "Giữ ghi chú này"
                );

        assertThat(pending.getNotes())
                .doesNotContain(CROSS);

        swap(6, 3);

        assertThat(b1.getPlace().getPlaceId())
                .isEqualTo(3L);

        assertThat(a2.getPlace().getPlaceId())
                .isEqualTo(6L);

        assertThat(b1.getTravelTimeMinutes())
                .isBetween(31, 60);

        assertThat(b2.getTravelTimeMinutes())
                .isBetween(31, 60);

        assertThat(b1.getNotes())
                .doesNotContain(CROSS);

        assertThat(b2.getNotes())
                .contains("Giữ ghi chú này")
                .doesNotContain(CROSS);

        verifyNoInteractions(selected);
    }

    private long areaWarnings(
            List<ItineraryItem> rows
    ) {
        return rows.stream()
                .filter(i ->
                        Objects.toString(
                                i.getNotes(),
                                ""
                        ).contains(CROSS)
                )
                .count();
    }

    // =====================================================
    // TEST 04 - TÌNH HUỐNG HỘI ĐỒNG NHẬN XÉT
    // =====================================================

    @Test
    @DisplayName("Hội đồng – từ 2A + 3B và 3A + 2B về 5A và 5B sau ba lần đổi")
    void tenStopsKeepWarningsUntilTheLastCrossingIsRemoved() {

        plan.setTravelPace("PACKED");

        // Ngày 1 gồm 2 điểm khu A và 3 điểm khu B.
        var first = List.of(
                stop(1, 8),
                stop(2, 10),
                stop(6, 13),
                stop(7, 15),
                stop(8, 17)
        );

        // Ngày 2 gồm 3 điểm khu A và 2 điểm khu B.
        var second = List.of(
                stop(3, 8),
                stop(4, 10),
                stop(5, 12),
                stop(9, 15),
                stop(10, 17)
        );

        // Tạo hai khu vực cách xa nhau.
        for (var rows : List.of(first, second)) {

            for (var item : rows) {

                long id = item.getPlace().getPlaceId();

                double base = id <= 5
                        ? 21.0
                        : 21.30;

                item.getPlace().setLatitude(
                        base + id * 0.001
                );
            }
        }

        setRows(
                day,
                first.toArray(ItineraryItem[]::new)
        );

        secondDay(
                second.toArray(ItineraryItem[]::new)
        );

        editTime(6, 13, 0);

        // Kiểm tra cảnh báo trước mỗi lần hoán đổi.
        for (int i = 0; i < 3; i++) {

            assertThat(areaWarnings(first))
                    .isEqualTo(1);

            assertThat(areaWarnings(second))
                    .isEqualTo(1);

            swap(
                    6 + i,
                    3 + i
            );
        }

        // Ngày 1 chỉ còn khu A.
        assertThat(first)
                .extracting(i ->
                        i.getPlace().getPlaceId()
                )
                .containsExactly(
                        1L,
                        2L,
                        3L,
                        4L,
                        5L
                );

        // Ngày 2 chỉ còn khu B.
        assertThat(second)
                .extracting(i ->
                        i.getPlace().getPlaceId()
                )
                .containsExactly(
                        6L,
                        7L,
                        8L,
                        9L,
                        10L
                );

        // Xóa cảnh báo khi đã gom đúng khu vực.
        for (var rows : List.of(first, second)) {

            assertThat(areaWarnings(rows))
                    .isZero();

            assertThat(rows)
                    .extracting(
                            ItineraryItem::getTravelTimeMinutes
                    )
                    .containsExactly(
                            0,
                            5,
                            5,
                            5,
                            5
                    );
        }

        verifyNoInteractions(selected);
    }

    // =====================================================
    // TEST 05
    // =====================================================

    @Test
    @DisplayName("Đổi điểm giữ nguyên giờ, chuyển ghi chú và chi phí theo điểm")
    void swapDoesNotChangeSlotsAndBothDaysRecheckHours() {

        var a = stop(1, 9);

        var b = stop(2, 13);

        setRows(day, a);

        secondDay(b);

        openOn(1, plan.getStartDate());

        openOn(2, plan.getEndDate());

        a.setNotes("Ghi chú A");
        b.setNotes("Ghi chú B");

        a.setEstimatedCost(
                BigDecimal.valueOf(50000)
        );

        b.setEstimatedCost(
                BigDecimal.valueOf(90000)
        );

        swap(1, 2);

        assertThat(a.getStartTime())
                .isEqualTo(LocalTime.of(9, 0));

        assertThat(a.getEndTime())
                .isEqualTo(LocalTime.of(10, 0));

        assertThat(b.getStartTime())
                .isEqualTo(LocalTime.of(13, 0));

        assertThat(b.getEndTime())
                .isEqualTo(LocalTime.of(14, 0));

        assertThat(a.getEstimatedCost())
                .isEqualByComparingTo("90000");

        assertThat(b.getEstimatedCost())
                .isEqualByComparingTo("50000");

        assertThat(a.getNotes())
                .contains(
                        "đóng cửa vào ngày này",
                        "Ghi chú B"
                );

        assertThat(b.getNotes())
                .contains(
                        "đóng cửa vào ngày này",
                        "Ghi chú A"
                );

        swap(1, 2);

        assertThat(a.getNotes())
                .isEqualTo("Ghi chú A");

        assertThat(b.getNotes())
                .isEqualTo("Ghi chú B");
    }

    // =====================================================
    // TEST 06
    // =====================================================

    @Test
    @DisplayName("Cập nhật cảnh báo khi có dữ liệu giờ mở cửa hoặc ngày đóng cửa")
    void editingKeepsMissingOpeningHoursWarningUntilHoursAreKnown() {

        var a = stop(1, 9);

        a.setNotes("Ghi chú riêng");

        setRows(day, a);

        editTime(1, 13, 0);

        editTime(1, 13, 0);

        assertThat(a.getNotes())
                .containsOnlyOnce("Chưa có dữ liệu giờ mở cửa")
                .contains("Ghi chú riêng");

        var window = openOn(
                1,
                plan.getStartDate()
        );

        editTime(1, 13, 0);

        assertThat(a.getNotes())
                .isEqualTo("Ghi chú riêng");

        window.setCloseTime(LocalTime.NOON);

        editTime(1, 13, 0);

        assertThat(a.getNotes())
                .contains(
                        "không phù hợp với giờ mở cửa",
                        "Ghi chú riêng"
                );

        window.setIsClosed(true);

        editTime(1, 13, 0);

        assertThat(a.getNotes())
                .contains(
                        "đóng cửa vào ngày này",
                        "Ghi chú riêng"
                );
    }

    // =====================================================
    // TEST 07
    // =====================================================

    @Test
    @DisplayName("Phân biệt trùng giờ, thiếu thời gian di chuyển và thiếu 15 phút nghỉ")
    void timeConflictsClearWhenTheGapIsEnough() {

        var a = stop(1, 9);

        var b = stop(2, 11);

        setRows(day, a, b);

        openOn(2, plan.getStartDate());

        // Hoạt động bị trùng giờ.
        editTime(2, 9, 30);

        assertThat(b.getNotes())
                .contains("trùng thời gian");

        // Chỉ có 2 phút để di chuyển.
        editTime(2, 10, 2);

        assertThat(b.getNotes())
                .contains("Không đủ thời gian di chuyển")
                .doesNotContain("trùng thời gian");

        // Có 5 phút di chuyển và 14 phút nghỉ.
        editTime(2, 10, 19);

        assertThat(b.getNotes())
                .contains("ít hơn 15 phút")
                .doesNotContain("Không đủ thời gian di chuyển");

        // Có đủ 5 phút di chuyển và 15 phút nghỉ.
        editTime(2, 10, 20);

        assertThat(b.getTravelTimeMinutes())
                .isEqualTo(5);

        assertThat(b.getNotes())
                .doesNotContain(
                        "trùng thời gian",
                        "Không đủ",
                        "ít hơn 15 phút"
                );
    }

    // =====================================================
    // TEST 08
    // =====================================================

    @Test
    @DisplayName("Thêm C giữa A và B rồi tạo lại lịch vẫn có đúng ba điểm")
    void createThenRegenerateRetainsTheAddedPlaceExactlyOnce() {

        var a = stop(1, 9);

        var b = stop(2, 13);

        var c = stop(3, 11);

        setRows(day, a, b);

        select(a, b);

        var added = itemService.create(
                1L,
                4L,
                new CreateRequest(
                        3L,
                        LocalTime.of(11, 0),
                        LocalTime.NOON,
                        null,
                        null,
                        null,
                        null
                )
        );

        assertThat(added.itemOrder())
                .isEqualTo(2);

        assertThat(b.getItemOrder())
                .isEqualTo(3);

        assertThat(chosen)
                .hasSize(3);

        assertThat(chosen.get(3L).getSource())
                .isEqualTo("USER");

        assertThat(chosen.get(3L).getPlace())
                .isSameAs(c.getPlace());

        assertThat(regenerate())
                .containsExactlyInAnyOrder(
                        1L,
                        2L,
                        3L
                );
    }

    // =====================================================
    // TEST 09
    // =====================================================

    @Test
    @DisplayName("Xóa B khỏi A, B, C rồi tạo lại chỉ còn A và C")
    void deletingLastInstanceThenGeneratingOnlyKeepsTheOtherTwoPoints() {

        var a = stop(1, 8);

        var b = stop(2, 11);

        var c = stop(3, 14);

        setRows(day, a, b, c);

        select(a, b, c);

        itemService.delete(
                1L,
                4L,
                2L
        );

        verify(items).delete(b);

        assertThat(c.getItemOrder())
                .isEqualTo(2);

        assertThat(chosen.keySet())
                .containsExactly(
                        1L,
                        3L
                );

        assertThat(chosen.values())
                .allMatch(row ->
                        row.getPriority() == 7
                );

        assertThat(regenerate())
                .containsExactlyInAnyOrder(
                        1L,
                        3L
                );
    }

    // =====================================================
    // TEST 10
    // =====================================================

    @Test
    @DisplayName("Xóa một lượt ghé vẫn giữ địa điểm của ngày còn lại")
    void deletingOneOfTwoVisitsPreservesTheSelectionOnTheOtherDay() {

        var a = stop(1, 9);

        var b = stop(2, 10);

        b.setPlace(a.getPlace());

        setRows(day, a);

        secondDay(b);

        itemService.delete(
                1L,
                4L,
                1L
        );

        verify(items).delete(a);

        verifyNoInteractions(selected);
    }

    // =====================================================
    // TEST 11
    // =====================================================

    @Test
    @DisplayName("Xóa lượt ghé cuối cùng sẽ bỏ địa điểm khỏi danh sách đã chọn")
    void deletingTheFinalVisitRemovesItsPlanPlace() {

        var a = stop(1, 9);

        setRows(day, a);

        select(a);

        var original = chosen.get(1L);

        itemService.delete(
                1L,
                4L,
                1L
        );

        verify(selected).delete(original);

        assertThat(chosen)
                .isEmpty();

        assertThat(day.getNotes())
                .contains("chưa có địa điểm");
    }

    // =====================================================
    // TEST 12
    // =====================================================

    @Test
    @DisplayName("Thay bằng điểm đã chọn giữ nguyên mức ưu tiên của điểm đó")
    void replacingWithAnExistingSelectionKeepsItsPriority() {

        var a = stop(1, 9);

        var b = stop(2, 10);

        setRows(day, a);

        select(a, b);

        var original = chosen.get(2L);

        itemService.update(
                1L,
                4L,
                1L,
                new UpdateRequest(
                        2L,
                        a.getStartTime(),
                        a.getEndTime(),
                        null,
                        null,
                        null,
                        null,
                        null
                )
        );

        assertThat(a.getPlace())
                .isSameAs(b.getPlace());

        assertThat(chosen.keySet())
                .containsExactly(2L);

        assertThat(chosen.get(2L))
                .isSameAs(original);

        assertThat(original.getPriority())
                .isEqualTo(7);

        verify(selected, never())
                .save(any(PlanPlace.class));
    }

    // =====================================================
    // TEST 13
    // =====================================================

    @Test
    @DisplayName("Hủy rồi khôi phục hoạt động cập nhật danh sách đã chọn")
    void cancellationAndRestorationUpdateTheSelection() {

        var a = stop(1, 9);

        setRows(day, a);

        select(a);

        changeStatus(
                a,
                "CANCELLED"
        );

        assertThat(chosen)
                .isEmpty();

        changeStatus(
                a,
                "PLANNED"
        );

        assertThat(chosen.keySet())
                .containsExactly(1L);

        assertThat(chosen.get(1L).getPlace())
                .isSameAs(a.getPlace());
    }

    // =====================================================
    // TEST 14
    // =====================================================

    @Test
    @DisplayName("Hủy một lượt ghé giữ ghi chú cá nhân và địa điểm ở ngày khác")
    void cancellingAnotherVisitPreservesOtherDaysAndPersonalNotes() {

        var a = stop(1, 9);

        var b = stop(2, 11);

        a.setNotes(
                "[Cảnh báo lịch trình] Giờ cũ\nGhi chú riêng"
        );

        a.setTravelTimeMinutes(99);

        a.setTravelDistanceMeters(15000L);

        b.setPlace(a.getPlace());

        setRows(day, a);

        secondDay(b);

        var response = changeStatus(
                a,
                "CANCELLED"
        );

        assertThat(response.notes())
                .isEqualTo("Ghi chú riêng");

        assertThat(response.travelTimeMinutes())
                .isNull();

        assertThat(a.getTravelDistanceMeters())
                .isNull();

        verifyNoInteractions(selected);
    }

    // =====================================================
    // TEST 15
    // =====================================================

    @Test
    @DisplayName("Có thể chọn lại điểm của một hoạt động đã hủy")
    void cancelledVisitIsNotADuplicateWhenReplacing() {

        var a = stop(1, 9);

        var b = stop(2, 13);

        b.setStatus("CANCELLED");

        setRows(day, a, b);

        select(a);

        service.edit(
                1L,
                2L,
                new EditRequest(
                        3L,
                        1L,
                        2L,
                        LocalTime.of(10, 0),
                        LocalTime.of(11, 0),
                        null
                )
        );

        assertThat(a.getPlace())
                .isSameAs(b.getPlace());

        assertThat(chosen.keySet())
                .containsExactly(2L);

        assertThat(b.getStatus())
                .isEqualTo("CANCELLED");
    }

    // =====================================================
    // TEST 16
    // =====================================================

    @Test
    @DisplayName("Sửa trực tiếp sang điểm đang có trong lịch yêu cầu dùng hoán đổi")
    void replacingAnActiveVisitWithAnotherActiveVisitIsRejected() {

        var a = stop(1, 9);

        var b = stop(2, 13);

        setRows(day, a, b);

        assertThatThrownBy(() ->
                service.edit(
                        1L,
                        2L,
                        new EditRequest(
                                3L,
                                1L,
                                2L,
                                LocalTime.of(10, 0),
                                LocalTime.of(11, 0),
                                null
                        )
                ))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("hoán đổi");

        assertThat(a.getPlace().getPlaceId())
                .isEqualTo(1L);

        assertThat(b.getPlace().getPlaceId())
                .isEqualTo(2L);

        verifyNoInteractions(selected);
    }

    // =====================================================
    // TEST 17
    // =====================================================

    @Test
    @DisplayName("Thêm điểm chờ không tạo bản ghi trùng hoặc cộng thời gian di chuyển")
    void addingAPendingVisitDoesNotDuplicateSelectionOrCountTravel() {

        var a = stop(1, 9);

        var b = stop(2, null);

        setRows(day, a);

        select(a, b);

        var response = itemService.create(
                1L,
                4L,
                new CreateRequest(
                        2L,
                        null,
                        null,
                        null,
                        null,
                        90,
                        "Cá nhân"
                )
        );

        assertThat(response.itemOrder())
                .isEqualTo(2);

        assertThat(response.startTime())
                .isNull();

        assertThat(response.endTime())
                .isNull();

        assertThat(response.travelTimeMinutes())
                .isNull();

        assertThat(response.notes())
                .contains(
                        "Cá nhân",
                        "chưa có khung giờ"
                );

        verify(selected, never())
                .save(any(PlanPlace.class));
    }

    // =====================================================
    // TEST 18
    // =====================================================

    @Test
    @DisplayName("Kéo thả giữ đúng thứ tự, tính lại chặng và từ chối ID trùng")
    void reorderPreservesRequestedOrderAndSelection() {

        setRows(
                day,
                stop(1, 9),
                stop(2, 12)
        );

        var rows = itemService.reorder(
                1L,
                4L,
                new ReorderRequest(
                        List.of(2L, 1L)
                )
        );

        assertThat(rows)
                .extracting(ItemResponse::placeId)
                .containsExactly(2L, 1L);

        assertThat(rows)
                .extracting(ItemResponse::itemOrder)
                .containsExactly(1, 2);

        assertThat(rows.getFirst().travelTimeMinutes())
                .isZero();

        assertThat(rows.getLast().travelTimeMinutes())
                .isPositive();

        assertThatThrownBy(() ->
                itemService.reorder(
                        1L,
                        4L,
                        new ReorderRequest(
                                List.of(2L, 2L)
                        )
                ))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getStatus())
                                .isEqualTo(HttpStatus.BAD_REQUEST)
                );

        verifyNoInteractions(selected);
    }

    // =====================================================
    // TEST 19
    // =====================================================

    @Test
    @DisplayName("Chặn xóa hoạt động của ngày đã bắt đầu hoặc hoàn thành")
    void lockedDayCannotChangeTheSelection() {

        setRows(
                day,
                stop(1, 9)
        );

        when(dayProgress.existsByDayDayIdAndStatusIn(
                eq(4L),
                any()
        )).thenReturn(true);

        assertThatThrownBy(() ->
                itemService.delete(
                        1L,
                        4L,
                        1L
                ))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getStatus())
                                .isEqualTo(HttpStatus.CONFLICT)
                );

        verifyNoInteractions(selected);

        verify(items, never())
                .delete(any(ItineraryItem.class));
    }

    // =====================================================
    // TEST 20
    // =====================================================

    @Test
    @DisplayName("Chặn hoán đổi khi ngày thứ hai đã bị khóa")
    void cannotSwapWithALockedDay() {

        var a = stop(1, 9);

        var b = stop(2, 13);

        setRows(day, a);

        secondDay(b);

        when(dayProgress.existsByDayDayIdAndStatusIn(
                eq(5L),
                any()
        )).thenReturn(true);

        assertThatThrownBy(() ->
                swap(1, 2)
        ).isInstanceOfSatisfying(
                ApiException.class,
                e -> assertThat(e.getStatus())
                        .isEqualTo(HttpStatus.CONFLICT)
        );

        assertThat(a.getPlace().getPlaceId())
                .isEqualTo(1L);

        assertThat(b.getPlace().getPlaceId())
                .isEqualTo(2L);

        verifyNoInteractions(selected);
    }
}