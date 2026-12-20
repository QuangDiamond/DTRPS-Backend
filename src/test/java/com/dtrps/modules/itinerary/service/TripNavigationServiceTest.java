package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.TripNavigationDtos.NextRouteResponse;
import com.dtrps.modules.itinerary.dto.TripProgressDtos.UpdateActivityRequest;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
import com.dtrps.modules.maps.dto.RouteResponse;
import com.dtrps.modules.maps.dto.RouteStep;
import com.dtrps.modules.maps.service.MapService;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpStatus.*;

@ExtendWith(MockitoExtension.class)
class TripNavigationServiceTest {
    private static final long USER = 10L, PLAN = 100L, ITINERARY = 7L;
    private static final long DAY = 70L, PROGRESS = 5L;
    private static final double LAT = 16.0544, LNG = 108.2022;

    @Mock TravelPlanRepository plans;
    @Mock ItineraryRepository itineraries;
    @Mock ItineraryDayRepository days;
    @Mock ItineraryItemRepository items;
    @Mock TripProgressRepository trips;
    @Mock TripDayProgressRepository dayProgress;
    @Mock ActivityProgressRepository activities;
    @Mock MapService maps;
    @Mock TripReminderService reminders;

    private TripNavigationService navigation;
    private TripProgressService progress;

    private final TravelPlan plan = new TravelPlan();
    private final Itinerary itinerary = new Itinerary();

    private TripProgress trip = new TripProgress();

    private final TripDayProgress state = new TripDayProgress();

    private final List<ItineraryDay> schedule = new ArrayList<>();
    private final List<ItineraryItem> stops = new ArrayList<>();
    private final List<ActivityProgress> records = new ArrayList<>();

    private final Map<Long, TripDayProgress> states = new LinkedHashMap<>();

    private ItineraryDay day;
    private ItineraryItem first, second;

    @BeforeEach
    void setUp() {
        navigation = new TripNavigationService(
                plans,
                itineraries,
                days,
                items,
                trips,
                dayProgress,
                activities,
                maps
        );

        progress = new TripProgressService(
                plans,
                itineraries,
                days,
                items,
                trips,
                dayProgress,
                activities
        );

        progress.setTripReminderService(reminders);

        User owner = new User();
        owner.setUserId(USER);

        plan.setUser(owner);
        plan.setPlanId(PLAN);
        plan.setStatus("IN_PROGRESS");
        plan.setStartDate(LocalDate.of(2026, 12, 1));
        plan.setEndDate(plan.getStartDate());

        itinerary.setItineraryId(ITINERARY);
        itinerary.setPlan(plan);
        itinerary.setStatus("ACTIVE");

        day = addDay(1);

        trip.setProgressId(PROGRESS);
        trip.setItinerary(itinerary);
        trip.setStatus("IN_PROGRESS");

        state.setProgress(trip);
        state.setDay(day);
        state.setStatus("IN_PROGRESS");

        states.put(DAY, state);

        first = item(day, 501L, 1, LAT, LNG);
        second = item(day, 502L, 2, 16.0600, 108.2100);

        stops.addAll(List.of(first, second));

        mockRepositories();

        var step = new RouteStep(
                "Rẽ phải",
                "turn-right",
                300,
                60,
                "300 m",
                16.05,
                108.2,
                16.051,
                108.201
        );

        var route = new RouteResponse(
                3000,
                600,
                "3 km",
                "10 phút",
                "poly",
                List.of(step)
        );

        lenient().when(
                maps.directions(
                        anyDouble(),
                        anyDouble(),
                        anyDouble(),
                        anyDouble(),
                        anyString()
                )
        ).thenReturn(route);
    }

    // Hai service cùng đọc và ghi trên một bộ dữ liệu cho mỗi test.
    private void mockRepositories() {
        lenient()
                .when(plans.findByPlanIdAndUserUserId(PLAN, USER))
                .thenReturn(Optional.of(plan));

        lenient()
                .when(plans.lockById(PLAN))
                .thenReturn(Optional.of(plan));

        lenient()
                .when(itineraries
                        .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                                PLAN,
                                "ACTIVE"
                        ))
                .thenReturn(Optional.of(itinerary));

        lenient()
                .when(days
                        .findByItineraryItineraryIdOrderByDayNumberAsc(
                                ITINERARY
                        ))
                .thenReturn(schedule);

        lenient()
                .when(items.findOrderedByDayId(anyLong()))
                .thenAnswer(c -> stops.stream()
                        .filter(i -> i.getDay()
                                .getDayId()
                                .equals(c.getArgument(0)))
                        .toList());

        lenient()
                .when(items.findById(anyLong()))
                .thenAnswer(c -> stops.stream()
                        .filter(i -> i.getItemId()
                                .equals(c.getArgument(0)))
                        .findFirst());

        lenient()
                .when(trips.findByItineraryItineraryId(ITINERARY))
                .thenAnswer(c -> Optional.ofNullable(trip));

        lenient()
                .when(trips.lockByItineraryId(ITINERARY))
                .thenAnswer(c -> Optional.ofNullable(trip));

        lenient()
                .when(trips.saveAndFlush(any(TripProgress.class)))
                .thenAnswer(c -> {
                    trip = c.getArgument(0);
                    trip.setProgressId(PROGRESS);
                    return trip;
                });

        lenient()
                .when(dayProgress
                        .findByProgressProgressIdAndDayDayId(
                                eq(PROGRESS),
                                anyLong()
                        ))
                .thenAnswer(c ->
                        Optional.ofNullable(states.get(c.getArgument(1)))
                );

        lenient()
                .when(dayProgress
                        .lockByProgressIdAndDayId(
                                eq(PROGRESS),
                                anyLong()
                        ))
                .thenAnswer(c ->
                        Optional.ofNullable(states.get(c.getArgument(1)))
                );

        lenient()
                .when(dayProgress
                        .findByProgressProgressIdOrderByDayDayNumberAsc(
                                PROGRESS
                        ))
                .thenAnswer(c -> List.copyOf(states.values()));

        lenient()
                .when(dayProgress.saveAndFlush(any(TripDayProgress.class)))
                .thenAnswer(c -> {
                    TripDayProgress saved = c.getArgument(0);

                    states.put(
                            saved.getDay().getDayId(),
                            saved
                    );

                    return saved;
                });

        lenient()
                .when(activities.findOrderedByProgressId(PROGRESS))
                .thenReturn(records);

        lenient()
                .when(activities.findOrderedByProgressIdAndDayId(
                        eq(PROGRESS),
                        anyLong()
                ))
                .thenAnswer(c -> records.stream()
                        .filter(a -> a.getItem()
                                .getDay()
                                .getDayId()
                                .equals(c.getArgument(1)))
                        .toList());

        lenient()
                .when(activities.lockByProgressIdAndItemId(
                        eq(PROGRESS),
                        anyLong()
                ))
                .thenAnswer(c -> records.stream()
                        .filter(a -> a.getItem()
                                .getItemId()
                                .equals(c.getArgument(1)))
                        .findFirst());

        lenient()
                .when(activities.saveAndFlush(any(ActivityProgress.class)))
                .thenAnswer(c -> {
                    ActivityProgress saved = c.getArgument(0);

                    if (!records.contains(saved)) {
                        records.add(saved);
                    }

                    return saved;
                });
    }

    private ItineraryDay addDay(int number) {
        var d = new ItineraryDay();

        d.setDayId(DAY + number - 1);
        d.setDayNumber(number);
        d.setItinerary(itinerary);

        schedule.add(d);

        plan.setEndDate(
                plan.getStartDate().plusDays(number - 1L)
        );

        return d;
    }

    private ItineraryItem item(
            ItineraryDay d,
            long id,
            int order,
            double lat,
            double lng) {

        var place = new Place();

        place.setPlaceId(id + 1000);
        place.setName("Điểm " + order);
        place.setAddress("Địa chỉ " + order);
        place.setLatitude(lat);
        place.setLongitude(lng);

        var i = new ItineraryItem();

        i.setItemId(id);
        i.setDay(d);
        i.setPlace(place);
        i.setItemOrder(order);
        i.setStatus("PLANNED");

        i.setStartTime(LocalTime.of(8 + order, 0));
        i.setEndTime(i.getStartTime().plusHours(1));

        return i;
    }

    private void clearTimes(ItineraryItem i) {
        i.setStartTime(null);
        i.setEndTime(null);
    }

    private ActivityProgress recordFor(
            ItineraryItem i,
            String status) {

        var a = new ActivityProgress();

        a.setItem(i);
        a.setProgress(trip);
        a.setStatus(status);

        records.add(a);

        return a;
    }

    private NextRouteResponse route(
            int number,
            String vehicle) {

        return navigation.getNextRoute(
                USER,
                PLAN,
                number,
                16.03,
                108.2,
                15.0,
                vehicle
        );
    }

    private NextRouteResponse next() {
        return route(1, "car");
    }

    private NextRouteResponse fromMeters(
            double meters,
            Double accuracy) {

        return navigation.getNextRoute(
                USER,
                PLAN,
                1,
                LAT + meters / 111_195.0,
                LNG,
                accuracy,
                "car"
        );
    }

    private void update(
            int number,
            long id,
            String status) {

        progress.updateActivity(
                USER,
                PLAN,
                number,
                id,
                new UpdateActivityRequest(
                        status,
                        "  Ghi chú  "
                )
        );
    }

    private String rejected(
            HttpStatus expected,
            Executable action) {

        var ex = assertThrows(ApiException.class, action);

        assertThat(ex.getStatus()).isEqualTo(expected);

        return ex.getMessage();
    }

    // =========================================================
    // CÁC CA KIỂM THỬ GỐC UTC051 ĐẾN UTC072
    // =========================================================

    @Test
    @DisplayName("UTC051 GPS hợp lệ trả tuyến có chỉ dẫn")
    void returnsRouteWithSteps() {
        var r = next();

        assertThat(r.itemId()).isEqualTo(501L);
        assertThat(r.route().distanceMeters()).isEqualTo(3000);
        assertThat(r.route().steps()).hasSize(1);
        assertThat(r.arrived()).isFalse();
        assertThat(r.lowAccuracy()).isFalse();

        verify(maps).directions(
                16.03,
                108.2,
                LAT,
                LNG,
                "car"
        );
    }

    @Test
    @DisplayName("UTC052 Đã đến điểm 1 thì dẫn tới điểm 2")
    void skipsHandledStops() {
        recordFor(first, "COMPLETED");

        var r = next();

        assertThat(r.itemId()).isEqualTo(502L);
        assertThat(r.itemOrder()).isEqualTo(2);
    }

    @Test
    @DisplayName("UTC053 Truyền đúng phương tiện bike")
    void passesVehicleToGoong() {
        assertThat(route(1, "bike").vehicle())
                .isEqualTo("bike");

        verify(maps).directions(
                16.03,
                108.2,
                LAT,
                LNG,
                "bike"
        );
    }

    @Test
    @DisplayName("UTC054 Thiếu phương tiện thì dùng car")
    void defaultVehicleIsCar() {
        assertThat(route(1, null).vehicle())
                .isEqualTo("car");

        assertThat(route(1, "  ").vehicle())
                .isEqualTo("car");
    }

    @Test
    @DisplayName("UTC055 Cách 30 m, GPS chỉ gợi ý đã đến")
    void arrivedDoesNotCallGoong() {
        var r = fromMeters(30, null);

        assertThat(r.arrived()).isTrue();
        assertThat(r.route().durationSeconds()).isZero();
        assertThat(r.route().polyline()).isEmpty();
        assertThat(r.route().steps()).isEmpty();
        assertThat(records).isEmpty();

        verifyNoInteractions(maps);

        verify(activities, never())
                .saveAndFlush(any(ActivityProgress.class));
    }

    @Test
    @DisplayName("UTC056 Bán kính tối thiểu 50 m")
    void arrivedWithinMinimumRadius() {
        assertThat(fromMeters(49, 10.0).arrived())
                .isTrue();

        assertThat(fromMeters(52, 10.0).arrived())
                .isFalse();
    }

    @Test
    @DisplayName("UTC057 Bán kính tối đa 100 m")
    void arrivalRadiusIsCapped() {
        assertThat(fromMeters(120, 150.0).arrived())
                .isFalse();

        verify(maps).directions(
                anyDouble(),
                anyDouble(),
                anyDouble(),
                anyDouble(),
                anyString()
        );
    }

    @Test
    @DisplayName("UTC058 Cách 79 m với sai số GPS 80 m")
    void arrivalRadiusFollowsAccuracy() {
        assertThat(fromMeters(79, 80.0).arrived())
                .isTrue();
    }

    @Test
    @DisplayName("UTC059 Sai số 250 m thì cảnh báo")
    void lowAccuracyAboveThreshold() {
        assertThat(fromMeters(3000, 250.0).lowAccuracy())
                .isTrue();
    }

    @Test
    @DisplayName("UTC060 Sai số đúng 200 m chưa cảnh báo")
    void lowAccuracyAtThreshold() {
        assertThat(fromMeters(3000, 200.0).lowAccuracy())
                .isFalse();
    }

    @Test
    @DisplayName("UTC061 Vĩ độ vượt giới hạn")
    void invalidLatitude() {
        assertThat(rejected(
                BAD_REQUEST,
                () -> navigation.getNextRoute(
                        USER,
                        PLAN,
                        1,
                        91,
                        108.2,
                        15.0,
                        "car"
                )
        )).isEqualTo("GPS hiện tại không có tọa độ hợp lệ");
    }

    @Test
    @DisplayName("UTC062 Kinh độ vượt giới hạn")
    void invalidLongitude() {
        assertThat(rejected(
                BAD_REQUEST,
                () -> navigation.getNextRoute(
                        USER,
                        PLAN,
                        1,
                        16.05,
                        -181,
                        15.0,
                        "car"
                )
        )).isEqualTo("GPS hiện tại không có tọa độ hợp lệ");
    }

    @Test
    @DisplayName("UTC063 Phương tiện không được hỗ trợ")
    void unknownVehicle() {
        assertThat(rejected(
                BAD_REQUEST,
                () -> route(1, "plane")
        )).isEqualTo(
                "Phương tiện phải là car, bike, taxi, truck hoặc hd"
        );
    }

    @Test
    @DisplayName("UTC064 Số ngày bằng 0")
    void invalidDayNumber() {
        assertThat(rejected(
                BAD_REQUEST,
                () -> route(0, "car")
        )).isEqualTo("Số ngày không hợp lệ");
    }

    @Test
    @DisplayName("UTC065 Không có ngày 9 trong lịch")
    void dayNotInItinerary() {
        assertThat(rejected(
                NOT_FOUND,
                () -> route(9, "car")
        )).isEqualTo("Không tìm thấy ngày trong lịch trình");
    }

    @Test
    @DisplayName("UTC066 Kế hoạch của người khác")
    void planOfAnotherUser() {
        assertThat(rejected(
                NOT_FOUND,
                () -> navigation.getNextRoute(
                        USER,
                        101L,
                        1,
                        16.03,
                        108.2,
                        15.0,
                        "car"
                )
        )).isEqualTo("Không tìm thấy kế hoạch du lịch");
    }

    @Test
    @DisplayName("UTC067 Kế hoạch chưa diễn ra")
    void planNotInProgress() {
        plan.setStatus("PLANNED");

        assertThat(rejected(CONFLICT, this::next))
                .isEqualTo(
                        "Chuyến đi chưa bắt đầu hoặc không còn đang diễn ra"
                );
    }

    @Test
    @DisplayName("UTC068 Ngày chưa bắt đầu")
    void dayNotStarted() {
        states.clear();

        assertThat(rejected(CONFLICT, this::next))
                .isEqualTo("Bạn chưa bắt đầu ngày này");
    }

    @Test
    @DisplayName("UTC069 Đã xử lý mọi điểm")
    void allStopsHandled() {
        recordFor(first, "COMPLETED");
        recordFor(second, "SKIPPED");

        assertThat(rejected(CONFLICT, this::next))
                .isEqualTo(
                        "Đã xử lý tất cả địa điểm; hãy hoàn thành ngày tham quan"
                );

        verifyNoInteractions(maps);
    }

    @Test
    @DisplayName("UTC070 Ngày rỗng không có tuyến")
    void dayWithoutItems() {
        stops.clear();

        assertThat(rejected(CONFLICT, this::next))
                .isEqualTo(
                        "Ngày này không có địa điểm để chỉ đường; bạn có thể hoàn thành ngày"
                );

        verifyNoInteractions(maps);
    }

    @Test
    @DisplayName("UTC071 Điểm tiếp theo thiếu tọa độ")
    void stopWithoutCoordinates() {
        first.getPlace().setLatitude(null);

        assertThat(rejected(UNPROCESSABLE_ENTITY, this::next))
                .isEqualTo(
                        "Địa điểm tiếp theo chưa có tọa độ hợp lệ để chỉ đường"
                );

        verifyNoInteractions(maps);
    }

    @Test
    @DisplayName("UTC072 GPS cách điểm đến hơn 2.500 km")
    void gpsFarFromDestination() {
        assertThat(rejected(
                UNPROCESSABLE_ENTITY,
                () -> navigation.getNextRoute(
                        USER,
                        PLAN,
                        1,
                        40.7,
                        -74.0,
                        15.0,
                        "car"
                )
        )).contains("cách địa điểm khoảng")
                .contains("km");

        verifyNoInteractions(maps);
    }

    // =========================================================
    // KIỂM TRA LỰA CHỌN ĐỊA ĐIỂM THEO LỊCH ĐÃ XẾP
    // =========================================================

    @Test
    void unscheduledWithoutCoordinatesIsNotADestination() {
        clearTimes(first);

        first.getPlace().setLatitude(null);

        var r = next();

        assertThat(r.itemId()).isEqualTo(502L);
        assertThat(r.itemOrder()).isEqualTo(2);

        verify(maps).directions(
                16.03,
                108.2,
                16.0600,
                108.2100,
                "car"
        );

        assertThat(first.getStatus()).isEqualTo("PLANNED");
        assertThat(first.getStartTime()).isNull();
    }

    @Test
    void dayWithOnlyUnscheduledStopsDoesNotRoute() {
        clearTimes(first);
        clearTimes(second);

        assertThat(rejected(CONFLICT, this::next))
                .contains("đã xếp giờ");

        verifyNoInteractions(maps);
    }

    @Test
    void remainingUnscheduledStopDoesNotTriggerDirections() {
        clearTimes(second);

        second.getPlace().setLongitude(null);

        recordFor(first, "COMPLETED");

        rejected(
                CONFLICT,
                () -> route(1, "bike")
        );

        verifyNoInteractions(maps);
    }

    @Test
    void invalidTimeIntervalsAreIgnored() {
        first.setEndTime(null);

        assertThat(next().itemId()).isEqualTo(502L);

        first.setEndTime(first.getStartTime());

        assertThat(next().itemId()).isEqualTo(502L);

        first.setEndTime(
                first.getStartTime().minusMinutes(1)
        );

        assertThat(next().itemId()).isEqualTo(502L);

        first.setStartTime(null);

        assertThat(next().itemId()).isEqualTo(502L);
    }

    @Test
    void inactiveItemsAreNotReactivatedByPendingProgress() {
        recordFor(first, "PENDING");

        for (String status : List.of(
                "CANCELLED",
                "SKIPPED",
                "COMPLETED"
        )) {
            first.setStatus(status);

            assertThat(next().itemId())
                    .isEqualTo(502L);
        }
    }

    @Test
    void cancelledDayHasNoRoute() {
        first.setStatus("CANCELLED");
        second.setStatus("CANCELLED");

        rejected(CONFLICT, this::next);

        verifyNoInteractions(maps);
    }

    @Test
    void handlesVisitsByItemIdNotPlaceId() {
        second.setPlace(first.getPlace());

        recordFor(first, "COMPLETED");
        recordFor(second, "PENDING");

        var r = next();

        assertThat(r.itemId()).isEqualTo(502L);

        assertThat(r.placeId())
                .isEqualTo(first.getPlace().getPlaceId());
    }

    @Test
    void respectsItemOrderAfterReorder() {
        first.setItemOrder(2);
        second.setItemOrder(1);

        assertThat(next().itemId()).isEqualTo(502L);
    }

    @Test
    void skippedProgressYieldsNextPendingStop() {
        recordFor(first, "SKIPPED");
        recordFor(second, "PENDING");

        assertThat(next().itemId()).isEqualTo(502L);
    }

    @Test
    void doesNotSilentlyJumpOverInvalidScheduledStop() {
        first.getPlace().setLongitude(Double.NaN);

        rejected(
                UNPROCESSABLE_ENTITY,
                this::next
        );

        assertThat(first.getStatus()).isEqualTo("PLANNED");

        verifyNoInteractions(maps);
    }

    @Test
    void rejectsInvalidAccuracy() {
        for (double a : List.of(
                -1.0,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                1_000_001.0
        )) {
            rejected(
                    BAD_REQUEST,
                    () -> fromMeters(3000, a)
            );
        }

        verifyNoInteractions(maps);
    }

    @Test
    void completedDayWithStaleStatusIsClosed() {
        state.setCompletedAt(Instant.now());

        rejected(CONFLICT, this::next);

        verifyNoInteractions(maps);
    }

    // =========================================================
    // ĐỒNG BỘ TIẾN ĐỘ, ĐIỀU HƯỚNG VÀ HOÀN THÀNH NGÀY
    // =========================================================

    @Test
    void unscheduledFirstStopDoesNotBlockWebOrFinish() {
        clearTimes(first);

        var list = progress
                .getProgress(USER, PLAN)
                .days()
                .getFirst()
                .activities();

        assertThat(list.getFirst().status())
                .isEqualTo("SKIPPED");

        assertThat(list.getFirst().activityProgressId())
                .isNull();

        assertThat(list.getLast().status())
                .isEqualTo("PENDING");

        assertThat(next().itemId())
                .isEqualTo(list.getLast().itemId());

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 1)
        );

        update(1, 502L, "COMPLETED");

        var result = progress.completeDay(USER, PLAN, 1);

        assertThat(result.status())
                .isEqualTo("COMPLETED");

        assertThat(result.days().getFirst().status())
                .isEqualTo("COMPLETED");

        assertThat(plan.getStatus())
                .isEqualTo("COMPLETED");

        assertThat(records).hasSize(1);

        assertThat(records.getFirst().getItem())
                .isSameAs(second);

        assertThat(first.getStatus())
                .isEqualTo("PLANNED");

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 1)
        );

        verify(reminders).remindTripReview(plan);
    }

    @Test
    void emptyDayCanBeFinishedManually() {
        stops.clear();

        assertThat(
                progress.completeDay(USER, PLAN, 1).status()
        ).isEqualTo("COMPLETED");

        assertThat(records).isEmpty();
    }

    @Test
    void onlyWaitingAndCancelledNeedsNoArtificialActivityRecords() {
        clearTimes(first);

        second.setStatus("CANCELLED");

        assertThat(
                progress.completeDay(USER, PLAN, 1).status()
        ).isEqualTo("COMPLETED");

        assertThat(records).isEmpty();

        verify(activities, never())
                .saveAndFlush(any(ActivityProgress.class));
    }

    @Test
    void invalidStopsCannotBeMarkedVisitedOrSkipped() {
        first.setEndTime(first.getStartTime());

        second.setStatus("CANCELLED");

        for (String status : List.of(
                "COMPLETED",
                "SKIPPED"
        )) {
            rejected(
                    CONFLICT,
                    () -> update(1, 501L, status)
            );

            rejected(
                    CONFLICT,
                    () -> update(1, 502L, status)
            );
        }

        clearTimes(first);

        rejected(
                CONFLICT,
                () -> update(1, 501L, "COMPLETED")
        );

        assertThat(records).isEmpty();
    }

    @Test
    void completedVisitDoesNotCoverASecondVisitOrUseStaleProgress() {
        second.setPlace(first.getPlace());

        recordFor(first, "COMPLETED");

        recordFor(
                item(day, 503L, 3, LAT, LNG),
                "SKIPPED"
        );

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 1)
        );

        assertThat(state.getStatus())
                .isEqualTo("IN_PROGRESS");

        assertThat(next().itemId())
                .isEqualTo(502L);

        update(1, 502L, "SKIPPED");

        assertThat(
                progress.completeDay(USER, PLAN, 1).status()
        ).isEqualTo("COMPLETED");
    }

    @Test
    void historicProgressIsNotOverwrittenByDisplayStatus() {
        clearTimes(first);

        second.setStatus("CANCELLED");

        recordFor(first, "COMPLETED");
        recordFor(second, "PENDING");

        var list = progress
                .getProgress(USER, PLAN)
                .days()
                .getFirst()
                .activities();

        assertThat(list.getFirst().status())
                .isEqualTo("COMPLETED");

        assertThat(list.getLast().status())
                .isEqualTo("SKIPPED");

        assertThat(records.getLast().getStatus())
                .isEqualTo("PENDING");
    }

    @Test
    void noFalseSkipsBeforeStart() {
        clearTimes(first);

        plan.setStatus("PLANNED");

        trip = null;

        states.clear();

        var result = progress.getProgress(USER, PLAN);

        assertThat(result.status())
                .isEqualTo("NOT_STARTED");

        assertThat(
                result.days()
                        .getFirst()
                        .activities()
                        .getFirst()
                        .status()
        ).isEqualTo("PENDING");

        assertThat(records).isEmpty();
    }

    @Test
    void manualSkipAllowedWithInvalidCoordinates() {
        first.getPlace().setLatitude(null);

        update(1, 501L, "SKIPPED");

        assertThat(records.getFirst().getCompletedAt())
                .isNull();

        assertThat(next().itemId())
                .isEqualTo(502L);
    }

    @Test
    void repeatedCompletionPreservesTimestampAndTrimsNotes() {
        var old = recordFor(first, "COMPLETED");

        var time = Instant.parse("2026-12-01T04:00:00Z");

        old.setCompletedAt(time);

        update(1, 501L, "COMPLETED");

        assertThat(records).hasSize(1);

        assertThat(old.getCompletedAt())
                .isEqualTo(time);

        assertThat(old.getNotes())
                .isEqualTo("Ghi chú");

        update(1, 501L, "SKIPPED");

        assertThat(old.getCompletedAt()).isNull();
    }

    @Test
    void mismatchedOwnerDayAndInvalidStatusAreRejected() {
        rejected(
                NOT_FOUND,
                () -> progress.completeDay(99L, PLAN, 1)
        );

        rejected(
                BAD_REQUEST,
                () -> update(1, 501L, "PENDING")
        );

        second.setDay(addDay(2));

        rejected(
                NOT_FOUND,
                () -> update(1, 502L, "COMPLETED")
        );

        assertThat(records).isEmpty();
    }

    @Test
    void staleRunningStatesAreRejected() {
        state.setCompletedAt(Instant.now());

        rejected(
                CONFLICT,
                () -> update(1, 501L, "SKIPPED")
        );

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 1)
        );

        rejected(
                CONFLICT,
                () -> progress.startDay(USER, PLAN, 1)
        );

        state.setCompletedAt(null);

        trip.setCompletedAt(Instant.now());

        rejected(CONFLICT, this::next);

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 1)
        );

        rejected(
                CONFLICT,
                () -> progress.startDay(USER, PLAN, 1)
        );
    }

    @Test
    void startingTwiceDoesNotDuplicateTheRunningDay() {
        assertThat(
                progress.startDay(USER, PLAN, 1).status()
        ).isEqualTo("IN_PROGRESS");

        assertThat(
                progress.startDay(USER, PLAN, 1).status()
        ).isEqualTo("IN_PROGRESS");

        verify(dayProgress, never())
                .saveAndFlush(any(TripDayProgress.class));

        verify(trips, never())
                .saveAndFlush(any(TripProgress.class));
    }

    @Test
    void cannotStartSecondDayUntilFirstFinished() {
        addDay(2);

        rejected(
                CONFLICT,
                () -> progress.startDay(USER, PLAN, 2)
        );

        assertThat(states).containsOnlyKeys(DAY);
    }

    @Test
    void finishingOneDayDoesNotFinishTheWholeTrip() {
        addDay(2);

        update(1, 501L, "COMPLETED");
        update(1, 502L, "SKIPPED");

        var result = progress.completeDay(USER, PLAN, 1);

        assertThat(result.days().getFirst().status())
                .isEqualTo("COMPLETED");

        assertThat(result.days().getLast().status())
                .isEqualTo("NOT_STARTED");

        assertThat(result.status())
                .isEqualTo("IN_PROGRESS");

        assertThat(plan.getStatus())
                .isEqualTo("IN_PROGRESS");

        verifyNoInteractions(reminders);
    }

    @Test
    void firstStartMovesDateRangeAndDoesNotWriteFakeSkips() {
        var today = LocalDate.now(
                ZoneId.of("Asia/Ho_Chi_Minh")
        );

        plan.setStatus("DRAFT");

        plan.setStartDate(today.plusDays(5));
        plan.setEndDate(today.plusDays(7));

        trip = null;

        states.clear();

        clearTimes(first);
        clearTimes(second);

        var result = progress.startDay(USER, PLAN, 1);

        assertThat(result.status())
                .isEqualTo("IN_PROGRESS");

        assertThat(result.days().getFirst().status())
                .isEqualTo("IN_PROGRESS");

        assertThat(result.days().getFirst().visitDate())
                .isEqualTo(today);

        assertThat(plan.getEndDate())
                .isEqualTo(today.plusDays(2));

        assertThat(plan.getStatus())
                .isEqualTo("IN_PROGRESS");

        assertThat(
                progress.completeDay(USER, PLAN, 1).status()
        ).isEqualTo("COMPLETED");

        assertThat(records).isEmpty();
    }

    @Test
    @DisplayName("Ghé lại cùng địa điểm ngày 2 phải xác nhận lượt mới")
    void revisitOnSecondDayRequiresSeparateConfirmation() {
        var day2 = addDay(2);

        var again = item(
                day2,
                503L,
                1,
                LAT,
                LNG
        );

        again.setPlace(first.getPlace());

        stops.add(again);

        clearTimes(second);

        update(1, 501L, "COMPLETED");

        progress.completeDay(USER, PLAN, 1);

        rejected(
                CONFLICT,
                () -> route(2, "car")
        );

        progress.startDay(USER, PLAN, 2);

        rejected(CONFLICT, this::next);

        var r = route(2, "car");

        assertThat(r.dayId())
                .isEqualTo(day2.getDayId());

        assertThat(r.itemId())
                .isEqualTo(503L);

        assertThat(r.placeId())
                .isEqualTo(first.getPlace().getPlaceId());

        rejected(
                CONFLICT,
                () -> progress.completeDay(USER, PLAN, 2)
        );

        verifyNoInteractions(reminders);

        update(2, 503L, "COMPLETED");

        assertThat(
                progress.completeDay(USER, PLAN, 2).status()
        ).isEqualTo("COMPLETED");

        assertThat(records)
                .extracting(a -> a.getItem().getItemId())
                .containsExactly(501L, 503L);

        verify(reminders).remindTripReview(plan);
    }
}