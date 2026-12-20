package com.dtrps.modules.itinerary.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.dtrps.modules.itinerary.dto.TripRecommendationOptions;
import com.dtrps.modules.itinerary.entity.PlanPlace;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.service.ItinerarySchedulingService.Schedule;
import com.dtrps.modules.itinerary.service.ItinerarySchedulingService.Visit;
import com.dtrps.modules.maps.service.GoongGateway;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Kiểm tra bộ xếp lịch luôn giữ đủ địa điểm và trả cảnh báo phù hợp. */
@ExtendWith(MockitoExtension.class)
class ItinerarySchedulingServiceTest {

    @Mock
    private PlaceOpeningHourRepository openingHours;

    @Mock
    private PlacePriceRepository prices;

    private ItinerarySchedulingService scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new ItinerarySchedulingService(
                openingHours,
                prices,
                new TravelDistanceMatrixService(null)
        );
    }

    // Giả lập ma trận Goong, không cần API key hoặc kết nối mạng.
    private ItinerarySchedulingService routesOf(int minutes) {
        return routes((a, b) -> minutes);
    }

    private ItinerarySchedulingService routes(IntBinaryOperator times) {
        GoongGateway gateway = (path, params) -> {
            assertThat(path).isEqualTo("/v2/distancematrix");
            return matrix(params, times);
        };

        return new ItinerarySchedulingService(
                openingHours,
                prices,
                new TravelDistanceMatrixService(
                        gateway,
                        System::nanoTime,
                        Duration.ZERO
                )
        );
    }

    private static int id(String point) {
        return (int) Math.round(
                (Double.parseDouble(point.split(",")[0]) - 21.0) * 1000
        );
    }

    private static com.fasterxml.jackson.databind.JsonNode matrix(
            Map<String, String> params,
            IntBinaryOperator times
    ) {
        var result = JsonNodeFactory.instance.objectNode();

        var rows = result.putArray("rows");

        for (String origin : params.get("origins").split("[|]")) {
            var elements = rows.addObject().putArray("elements");

            for (String destination : params.get("destinations").split("[|]")) {
                int minutes = origin.equals(destination)
                        ? 0
                        : times.applyAsInt(id(origin), id(destination));

                var element = elements.addObject().put("status", "OK");

                element.putObject("duration")
                        .put("value", minutes * 60);

                element.putObject("distance")
                        .put("value", minutes * 400);
            }
        }

        return result;
    }

    private static TravelPlan plan(int days, String pace) {
        TravelPlan plan = new TravelPlan();

        plan.setStartDate(LocalDate.of(2026, 12, 1));
        plan.setEndDate(LocalDate.of(2026, 12, days));
        plan.setTravelPace(pace);
        plan.setGroupSize(2);

        return plan;
    }

    private static List<PlanPlace> places(int count) {
        List<PlanPlace> rows = new ArrayList<>();

        for (long i = 1; i <= count; i++) {
            Place place = new Place();

            place.setPlaceId(i);
            place.setName("Điểm " + i);
            place.setStatus("ACTIVE");

            PlanPlace row = new PlanPlace();

            row.setPlanPlaceId(i);
            row.setPlace(place);

            rows.add(row);
        }

        return rows;
    }

    private static List<PlanPlace> locatedPlaces(int count) {
        List<PlanPlace> result = places(count);

        for (PlanPlace row : result) {
            row.getPlace().setLatitude(
                    21.0 + row.getPlanPlaceId() * 0.001
            );

            row.getPlace().setLongitude(105.85);
        }

        return result;
    }

    private static PlaceOpeningHour window(int day, int start, int end) {
        var opening = new PlaceOpeningHour();

        opening.setDayOfWeek(
                (short) LocalDate.of(2026, 12, day)
                        .getDayOfWeek()
                        .getValue()
        );

        opening.setOpenTime(LocalTime.of(start, 0));
        opening.setCloseTime(LocalTime.of(end, 0));

        return opening;
    }

    // Kiểm tra cả địa điểm đã có giờ và địa điểm chưa có giờ.
    private static void checkSchedule(
            Schedule schedule,
            List<PlanPlace> selected
    ) {
        assertThat(
                schedule.days().stream()
                        .flatMap(List::stream)
                        .map(v -> v.place().getPlaceId())
                        .toList()
        ).containsExactlyInAnyOrderElementsOf(
                selected.stream()
                        .map(r -> r.getPlace().getPlaceId())
                        .toList()
        );

        for (var day : schedule.days()) {
            LocalTime previousEnd = null;
            boolean pending = false;

            for (Visit visit : day) {

                if (visit.start() == null || visit.end() == null) {
                    pending = true;

                    assertThat(visit.start()).isNull();
                    assertThat(visit.end()).isNull();
                    assertThat(visit.travelMinutes()).isNull();
                    assertThat(visit.travelDistanceMeters()).isNull();

                    assertThat(visit.note())
                            .contains("[Cảnh báo lịch trình]");

                } else {
                    assertThat(pending)
                            .as("Điểm chờ phải ở cuối ngày")
                            .isFalse();

                    assertThat(visit.start())
                            .isAfterOrEqualTo(LocalTime.of(8, 0));

                    assertThat(visit.end())
                            .isAfter(visit.start())
                            .isBeforeOrEqualTo(LocalTime.of(20, 0));

                    if (previousEnd != null) {
                        int leg = visit.travelMinutes() == null
                                ? 30
                                : visit.travelMinutes();

                        assertThat(visit.start())
                                .isAfterOrEqualTo(
                                        previousEnd.plusMinutes(15L + leg)
                                );
                    }

                    previousEnd = visit.end();
                }
            }
        }
    }

    @Test
    @DisplayName("Quá tải vẫn giữ đủ 10 điểm")
    void tooManyPlacesStillScheduled() {
        var selected = places(10);

        var schedule = scheduler.arrange(
                plan(1, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days()).hasSize(1);

        assertThat(schedule.days().getFirst())
                .filteredOn(Visit::hasTimeSlot)
                .hasSize(4);

        assertThat(schedule.warnings())
                .anyMatch(w -> w.contains("nhiều hơn nhịp độ"));

        assertThat(schedule.warnings())
                .anyMatch(w -> w.contains("6 địa điểm chưa có khung giờ"));

        assertThat(schedule.warnings())
                .noneMatch(w -> w.contains("Tổng thời gian di chuyển"));
    }

    @Test
    @DisplayName("Ít địa điểm hơn số ngày")
    void fewerPlacesThanDays() {
        var selected = places(2);

        var schedule = scheduler.arrange(
                plan(3, "RELAXED"),
                selected
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days())
                .extracting(List::size)
                .containsExactly(1, 1, 0);

        assertThat(schedule.warnings())
                .anyMatch(w ->
                        w.startsWith("Ngày 3:")
                                && w.contains("chưa có địa điểm")
                );
    }

    @Test
    @DisplayName("Địa điểm đóng cửa không được gán giờ giả")
    void closedPlaceStillScheduled() {
        var closed = window(1, 8, 20);

        closed.setIsClosed(true);

        when(openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(1L))
                .thenReturn(List.of());

        when(openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(2L))
                .thenReturn(List.of(closed));

        var selected = locatedPlaces(2);

        var schedule = scheduler.arrange(
                plan(1, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        var pending = schedule.days().getFirst().getLast();

        assertThat(pending.place().getPlaceId())
                .isEqualTo(2L);

        assertThat(pending.hasTimeSlot()).isFalse();

        assertThat(pending.note()).contains("mở cửa");

        assertThat(schedule.warnings())
                .anyMatch(w -> w.contains("Điểm 2"));
    }

    @Test
    @DisplayName("Lịch thông thường không phát sinh cảnh báo sai")
    void normalCaseHasNoWarnings() {
        var selected = locatedPlaces(4);

        for (var row : selected) {
            when(openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(
                    row.getPlace().getPlaceId()
            )).thenReturn(
                    List.of(
                            window(1, 9, 18),
                            window(2, 9, 18)
                    )
            );
        }

        var schedule = routesOf(10).arrange(
                plan(2, "BALANCED"),
                selected,
                21.0,
                105.85
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.warnings()).isEmpty();

        assertThat(schedule.days())
                .hasSize(2)
                .allSatisfy(day -> {
                    assertThat(day)
                            .hasSize(2)
                            .allMatch(v ->
                                    v.hasTimeSlot() && v.note() == null
                            );

                    assertThat(day.getFirst().start())
                            .isEqualTo(LocalTime.of(9, 0));

                    assertThat(day.getLast().travelMinutes())
                            .isEqualTo(10);
                });
    }

    @Test
    @DisplayName("Thiếu tọa độ không tạo cảnh báo sai 90 hoặc 180 phút")
    void missingCoordinatesAreNotLongRoutes() {
        var selected = places(4);

        var schedule = scheduler.arrange(
                plan(2, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days())
                .hasSize(2)
                .allSatisfy(day -> {
                    assertThat(day)
                            .hasSize(2)
                            .allMatch(Visit::hasTimeSlot);

                    assertThat(day.getFirst().start())
                            .isEqualTo(LocalTime.of(8, 0));

                    assertThat(day.getLast().travelMinutes())
                            .isNull();

                    assertThat(day.getLast().travelDistanceMeters())
                            .isNull();

                    assertThat(day.getLast().note())
                            .contains("Thiếu tọa độ");
                });

        assertThat(schedule.warnings())
                .anyMatch(w -> w.contains("vị trí xuất phát"));

        assertThat(schedule.warnings())
                .noneMatch(w ->
                        w.contains("90 phút")
                                || w.contains("180 phút")
                                || w.contains("Chặng di chuyển dài")
                                || w.contains("Tổng thời gian di chuyển")
                );
    }

    @Test
    @DisplayName("Có tọa độ nhưng không có Goong vẫn tính được thời gian ước lượng")
    void validCoordinatesWithoutGoongStillGiveAnEstimate() {
        var selected = locatedPlaces(2);

        var schedule = scheduler.arrange(
                plan(1, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        var second = schedule.days().getFirst().getLast();

        assertThat(second.travelMinutes())
                .isPositive()
                .isLessThan(60);

        assertThat(second.travelDistanceMeters())
                .isPositive();

        assertThat(second.note())
                .contains("ước lượng");
    }

    @Test
    @DisplayName("Chặng di chuyển thực sự quá dài vẫn phát cảnh báo")
    void confirmedLongRoutesStillWarnWhenTheyCannotBeSplit() {
        var selected = locatedPlaces(3);

        var schedule = routesOf(90).arrange(
                plan(1, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days().getFirst())
                .extracting(Visit::travelMinutes)
                .containsExactly(0, 90, 90);

        assertThat(schedule.warnings())
                .anyMatch(w -> w.contains("180 phút"));

        assertThat(schedule.warnings())
                .filteredOn(w -> w.contains("Chặng di chuyển dài"))
                .hasSize(2);
    }

    @Test
    @DisplayName("Phân bổ chặng di chuyển dài sang nhiều ngày")
    void twoDaysCanShareTwoLongLegs() {
        var selected = locatedPlaces(4);

        var schedule = routesOf(90).arrange(
                plan(2, "BALANCED"),
                selected,
                21.0,
                105.85
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days())
                .hasSize(2)
                .allSatisfy(day ->
                        assertThat(day)
                                .extracting(Visit::travelMinutes)
                                .containsExactly(0, 90)
                );

        assertThat(schedule.warnings())
                .noneMatch(w -> w.contains("180 phút"));
    }

    @Test
    @DisplayName("Ưu tiên giữ địa điểm vào ngày có mở cửa")
    void closedDaysAreNotUsedForOverflowWhenAnOpenDayExists() {
        var selected = locatedPlaces(2);

        for (var row : selected) {
            when(openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(
                    row.getPlace().getPlaceId()
            )).thenReturn(
                    List.of(window(1, 9, 11))
            );
        }

        var schedule = routesOf(10).arrange(
                plan(2, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        assertThat(schedule.days())
                .extracting(List::size)
                .containsExactly(2, 0);

        assertThat(schedule.days().getFirst().getFirst().hasTimeSlot())
                .isTrue();

        assertThat(schedule.days().getFirst().getLast().hasTimeSlot())
                .isFalse();
    }

    @Test
    @DisplayName("Địa điểm chưa xếp giờ không được tính vào tổng di chuyển")
    void overflowIsNotCountedAsDistanceEvenWithValidRoutes() {
        var selected = locatedPlaces(10);

        var schedule = routesOf(20).arrange(
                plan(1, "BALANCED"),
                selected
        );

        checkSchedule(schedule, selected);

        var day = schedule.days().getFirst();

        assertThat(day)
                .filteredOn(Visit::hasTimeSlot)
                .hasSize(4);

        assertThat(
                day.stream()
                        .filter(v -> v.travelMinutes() != null)
                        .mapToInt(Visit::travelMinutes)
                        .sum()
        ).isEqualTo(60);

        assertThat(schedule.warnings())
                .noneMatch(w -> w.contains("Tổng thời gian di chuyển"));
    }

    @Test
    @DisplayName("Chỉ báo tổng thời gian tối thiểu khi thiếu dữ liệu một số chặng")
    void partialTravelOnlyReportsTheKnownMinimum() {
        var rows = locatedPlaces(3);

        var day = List.of(
                new Visit(
                        rows.get(0).getPlace(),
                        LocalTime.of(8, 0),
                        LocalTime.of(9, 0),
                        0,
                        null,
                        null,
                        0L
                ),
                new Visit(
                        rows.get(1).getPlace(),
                        LocalTime.of(12, 0),
                        LocalTime.of(13, 0),
                        130,
                        null,
                        null,
                        38000L
                ),
                new Visit(
                        rows.get(2).getPlace(),
                        LocalTime.of(14, 0),
                        LocalTime.of(15, 0),
                        null,
                        null,
                        null,
                        null
                )
        );

        assertThat(scheduler.dayWarnings(day, plan(1, "BALANCED")))
                .anyMatch(w -> w.contains("ít nhất 130 phút"));
    }

    private static void category(
            PlanPlace row,
            String parent,
            String code
    ) {
        var group = new PlaceCategory();
        group.setCode(parent);

        var type = new PlaceCategory();
        type.setCode(code);
        type.setParent(group);

        row.getPlace().setCategory(type);
    }

    private static PlaceOpeningHour hours(int day, int from, int to) {
        var h = window(day, 8, 20);

        h.setOpenTime(LocalTime.of(from / 60, from % 60));
        h.setCloseTime(LocalTime.of(to / 60, to % 60));

        return h;
    }

    private void hours(long id, PlaceOpeningHour... hours) {
        when(openingHours.findByPlacePlaceIdOrderByDayOfWeekAsc(id))
                .thenReturn(List.of(hours));
    }

    static int clusterTime(int a, int b) {
        if ((a <= 5) != (b <= 5)) {
            return 90;
        }

        return (a <= 2) != (b <= 2)
                || (a <= 8) != (b <= 8)
                ? 31
                : 10;
    }

    @Test
    @DisplayName("Hội đồng: hai khu, mỗi khu gồm hai nhóm con cách nhau 31 phút")
    void separatesBothAreasEvenWhenThereAreFourSubgroups() {
        int[][] windows = {
                {480, 1200, 540, 780},
                {570, 1110, 690, 900},
                {630, 990, 690, 870},
                {690, 1050, 480, 1050},
                {480, 1200, 630, 1170},
                {600, 990, 480, 810},
                {870, 1140, 570, 1170},
                {720, 1020, 480, 1140},
                {510, 600, 540, 1020},
                {840, 1020, 630, 1110}
        };

        var all = locatedPlaces(10);

        for (int i = 0; i < 10; i++) {
            int[] w = windows[i];

            category(all.get(i), "shopping", "craftVillage");

            hours(
                    i + 1L,
                    hours(1, w[0], w[1]),
                    hours(2, w[2], w[3])
            );
        }

        var input = List.of(4, 8, 5, 9, 3, 2, 1, 6, 7, 10)
                .stream()
                .map(i -> all.get(i - 1))
                .toList();

        var scheduler = routes(
                ItinerarySchedulingServiceTest::clusterTime
        );

        for (String pace : List.of("BALANCED", "PACKED")) {

            for (var selection : List.of(input, input.reversed())) {

                var result = scheduler.arrange(
                        plan(2, pace),
                        selection
                );

                checkSchedule(result, all);

                for (int d = 0; d < 2; d++) {
                    var day = result.days().get(d);

                    assertThat(day)
                            .hasSize(5)
                            .allMatch(Visit::hasTimeSlot);

                    assertThat(
                            day.stream()
                                    .mapToInt(Visit::travelMinutes)
                                    .sum()
                    ).isEqualTo(61);

                    for (Visit v : day) {
                        int index = v.place()
                                .getPlaceId()
                                .intValue() - 1;

                        assertThat(index / 5)
                                .isEqualTo(d);

                        assertThat(v.start().toSecondOfDay() / 60)
                                .isGreaterThanOrEqualTo(
                                        windows[index][d * 2]
                                );

                        assertThat(v.end().toSecondOfDay() / 60)
                                .isLessThanOrEqualTo(
                                        windows[index][d * 2 + 1]
                                );
                    }
                }

                assertThat(result.warnings())
                        .noneMatch(s ->
                                s.contains("chặng dài giữa khu vực")
                        );
            }
        }
    }

    @Test
    void mandatoryCrossingPersistsOnBothDaysButHasOneOverviewWarning() {
        var selected = locatedPlaces(10);

        for (var row : selected) {
            long id = row.getPlanPlaceId();

            category(row, "shopping", "craftVillage");

            hours(
                    id,
                    window(
                            id <= 2 || id >= 6 && id <= 8 ? 1 : 2,
                            8,
                            20
                    )
            );
        }

        var result = routes(
                ItinerarySchedulingServiceTest::clusterTime
        ).arrange(
                plan(2, "PACKED"),
                selected
        );

        checkSchedule(result, selected);

        for (var day : result.days()) {

            assertThat(day)
                    .hasSize(5)
                    .allMatch(Visit::hasTimeSlot);

            assertThat(day)
                    .anyMatch(v ->
                            v.note() != null
                                    && v.note().contains("vào các ngày 1, 2")
                    );
        }

        assertThat(result.warnings())
                .filteredOn(s -> s.contains("chặng dài giữa khu vực"))
                .hasSize(1);
    }

    @Test
    void freesAnEarlyWindowByMovingTheFlexiblePlaceToTheSecondDay() {
        var selected = locatedPlaces(3);

        hours(
                1L,
                window(1, 8, 10),
                window(2, 8, 13)
        );

        hours(
                2L,
                window(1, 8, 10),
                window(2, 8, 10)
        );

        hours(
                3L,
                window(1, 8, 10),
                window(2, 8, 10)
        );

        var result = routesOf(10).arrange(
                plan(2, "BALANCED"),
                selected
        );

        checkSchedule(result, selected);

        var last = result.days().get(1).getLast();

        assertThat(last.place().getPlaceId())
                .isEqualTo(1L);

        assertThat(last.start())
                .isEqualTo(LocalTime.of(10, 25));

        assertThat(
                result.days().stream().flatMap(List::stream)
        ).allMatch(Visit::hasTimeSlot);
    }

    @Test
    void originChangesArrivalButIsNotAnExtraStop() {
        var selected = locatedPlaces(1);

        hours(
                1L,
                window(1, 8, 10),
                window(2, 8, 13)
        );

        var engine = routesOf(90);

        var one = engine.arrange(
                plan(1, "BALANCED"),
                selected,
                21.0,
                105.85
        );

        assertThat(one.days().getFirst().getFirst().hasTimeSlot())
                .isFalse();

        var two = engine.arrange(
                plan(2, "BALANCED"),
                selected,
                21.0,
                105.85
        );

        checkSchedule(two, selected);

        assertThat(two.days().get(1).getFirst().start())
                .isEqualTo(LocalTime.of(8, 0));
    }

    @Test
    void restaurantsUseSeparateMealsWhenPossible() {
        var selected = locatedPlaces(3);

        selected.forEach(row ->
                category(row, "fnb", "restaurant")
        );

        var result = routesOf(10).arrange(
                plan(1, "BALANCED"),
                selected
        );

        assertThat(result.days().getFirst())
                .extracting(Visit::start)
                .containsExactly(
                        LocalTime.of(8, 0),
                        LocalTime.of(11, 0),
                        LocalTime.of(17, 30)
                );
    }

    @Test
    void lunchShouldNotCostTheNextStopItsOnlySlot() {
        var rows = locatedPlaces(3);

        category(rows.get(1), "fnb", "restaurant");

        hours(1L, window(1, 8, 10));
        hours(2L, hours(1, 600, 810));
        hours(3L, hours(1, 720, 855));

        var result = routesOf(10).arrange(
                plan(1, "BALANCED"),
                rows
        );

        checkSchedule(result, rows);

        assertThat(result.days().getFirst())
                .allMatch(Visit::hasTimeSlot);

        assertThat(result.days().getFirst().getLast().end())
                .isEqualTo(LocalTime.of(14, 5));
    }

    @Test
    void nightMarketUsesEveningAndCanFinishAfterEight() {
        var rows = locatedPlaces(1);

        category(
                rows.getFirst(),
                "shopping",
                "nightMarket"
        );

        var first = scheduler.arrange(
                plan(1, "BALANCED"),
                rows
        ).days().getFirst().getFirst();

        assertThat(first.start())
                .isAfterOrEqualTo(LocalTime.of(17, 0));

        assertThat(first.note())
                .contains("giờ mở cửa");

        hours(1L, window(1, 19, 23));

        var second = scheduler.arrange(
                plan(1, "BALANCED"),
                rows
        ).days().getFirst().getFirst();

        assertThat(second.start())
                .isEqualTo(LocalTime.of(19, 0));

        assertThat(second.end())
                .isEqualTo(LocalTime.of(20, 30));
    }

    @Test
    void largerTripKeepsAllStopsAndRespectsTheClock() {
        var rows = locatedPlaces(15);

        var schedule = routes(
                (a, b) -> (a - 1) / 5 == (b - 1) / 5
                        ? 10
                        : 90
        ).arrange(
                plan(3, "PACKED"),
                rows
        );

        checkSchedule(schedule, rows);

        for (var day : schedule.days()) {

            assertThat(day)
                    .hasSize(5)
                    .allMatch(Visit::hasTimeSlot);

            assertThat(
                    day.stream()
                            .mapToInt(Visit::travelMinutes)
                            .sum()
            ).isEqualTo(40);
        }
    }

    @Test
    void cachesByDirectionModeAndCoordinatesAndExpires() {
        AtomicLong time = new AtomicLong();

        var requests = new ArrayList<Map<String, String>>();

        GoongGateway gateway = (path, params) -> {
            requests.add(params);

            return matrix(
                    params,
                    (a, b) -> a < b ? 11 : 22
            );
        };

        var engine = new TravelDistanceMatrixService(
                gateway,
                time::get,
                Duration.ZERO
        );

        var plan = plan(2, "BALANCED");

        var points = locatedPlaces(10)
                .stream()
                .map(PlanPlace::getPlace)
                .toList();

        var first = engine.build(plan, points);

        assertThat(requests).hasSize(4);

        assertThat(
                first.leg(points.get(0), points.get(1)).minutes()
        ).isEqualTo(11);

        assertThat(
                first.leg(points.get(1), points.get(0)).minutes()
        ).isEqualTo(22);

        engine.build(plan, points.reversed());

        assertThat(requests).hasSize(4);

        plan.setRecommendationOptions(
                new TripRecommendationOptions(
                        List.of("hanoi"),
                        null,
                        null,
                        List.of(),
                        "DEFAULT",
                        List.of("walk", "car")
                )
        );

        engine.build(plan, points);

        assertThat(requests).hasSize(4);

        plan.setRecommendationOptions(
                new TripRecommendationOptions(
                        List.of("hanoi"),
                        null,
                        null,
                        List.of(),
                        "DEFAULT",
                        List.of("walk", "motorbike")
                )
        );

        engine.build(plan, points);

        assertThat(requests).hasSize(8);

        assertThat(requests.getLast())
                .containsEntry("vehicle", "bike");

        points.getFirst().setLatitude(21.123);

        engine.build(plan, points);

        assertThat(requests).hasSize(11);

        time.addAndGet(Duration.ofMinutes(31).toNanos());

        engine.build(plan, points);

        assertThat(requests).hasSize(15);

        plan.setRecommendationOptions(
                new TripRecommendationOptions(
                        List.of("hanoi"),
                        "walk",
                        null,
                        List.of(),
                        "DEFAULT"
                )
        );

        var walking = engine.build(plan, points);

        assertThat(
                walking.leg(points.get(0), points.get(1)).estimated()
        ).isTrue();

        assertThat(requests).hasSize(15);
    }

    @Test
    void rateLimitKeepsSuccessfulCellsAndDoesNotCacheEstimates() {
        var count = new AtomicInteger();

        var time = new AtomicLong();

        var service = new TravelDistanceMatrixService(
                (path, params) -> {
                    if (count.incrementAndGet() == 2) {
                        return JsonNodeFactory.instance
                                .objectNode()
                                .put("status", "OVER_RATE_LIMIT");
                    }

                    return matrix(params, (a, b) -> 12);
                },
                time::get,
                Duration.ZERO
        );

        var plan = plan(2, "BALANCED");

        var points = locatedPlaces(10)
                .stream()
                .map(PlanPlace::getPlace)
                .toList();

        var first = service.build(plan, points);

        assertThat(
                first.leg(
                        points.getFirst(),
                        points.get(1)
                ).estimated()
        ).isFalse();

        assertThat(
                first.leg(
                        points.getFirst(),
                        points.get(6)
                ).estimated()
        ).isTrue();

        service.build(plan, points);

        assertThat(count.get()).isEqualTo(2);

        time.addAndGet(Duration.ofSeconds(31).toNanos());

        var retry = service.build(plan, points);

        assertThat(
                retry.leg(
                        points.getFirst(),
                        points.get(6)
                ).estimated()
        ).isFalse();

        assertThat(count.get()).isEqualTo(5);
    }

    @Test
    void concurrentRequestsShareTheSameRouteData() throws Exception {
        var count = new AtomicInteger();

        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var service = new TravelDistanceMatrixService(
                (path, params) -> {
                    count.incrementAndGet();

                    entered.countDown();

                    try {
                        assertThat(
                                release.await(5, TimeUnit.SECONDS)
                        ).isTrue();

                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();

                        throw new AssertionError(e);
                    }

                    return matrix(params, (a, b) -> 10);
                },
                System::nanoTime,
                Duration.ZERO
        );

        var points = locatedPlaces(2)
                .stream()
                .map(PlanPlace::getPlace)
                .toList();

        try (var pool = Executors.newFixedThreadPool(2)) {

            Callable<Integer> task = () -> service.build(
                    plan(1, "PACKED"),
                    points
            ).leg(
                    points.getFirst(),
                    points.getLast()
            ).minutes();

            var first = pool.submit(task);

            assertThat(
                    entered.await(5, TimeUnit.SECONDS)
            ).isTrue();

            var second = pool.submit(task);

            release.countDown();

            assertThat(
                    first.get(5, TimeUnit.SECONDS)
            ).isEqualTo(10);

            assertThat(
                    second.get(5, TimeUnit.SECONDS)
            ).isEqualTo(10);

            assertThat(count.get()).isEqualTo(1);

        } finally {
            release.countDown();
        }
    }

    @Test
    void suppliedOriginDoesNotCauseTheFirstDayToBeSkipped() {
        var rows = locatedPlaces(1);

        hours(
                1L,
                window(1, 8, 18),
                window(2, 8, 18)
        );

        var result = routesOf(90).arrange(
                plan(2, "BALANCED"),
                rows,
                21.0,
                105.85
        );

        assertThat(result.days().getFirst().getFirst().start())
                .isEqualTo(LocalTime.of(9, 30));

        assertThat(result.days().get(1))
                .isEmpty();
    }

    @Test
    void aShorterEveningWindowStillAllowsTheActualOpeningTime() {
        var rows = locatedPlaces(1);

        category(
                rows.getFirst(),
                "shopping",
                "nightMarket"
        );

        hours(1L, window(1, 16, 18));

        var v = scheduler.arrange(
                plan(1, "BALANCED"),
                rows
        ).days().getFirst().getFirst();

        assertThat(v.start())
                .isEqualTo(LocalTime.of(16, 0));

        assertThat(v.end())
                .isEqualTo(LocalTime.of(17, 30));
    }

    @Test
    void fourLateOpeningStopsAreSharedBetweenBothDays() {
        var rows = locatedPlaces(4);

        for (var row : rows) {
            hours(
                    row.getPlace().getPlaceId(),
                    hours(1, 630, 1200),
                    hours(2, 630, 1200)
            );
        }

        var result = routesOf(10).arrange(
                plan(2, "BALANCED"),
                rows
        );

        checkSchedule(result, rows);

        assertThat(result.days())
                .allSatisfy(day ->
                        assertThat(day)
                                .hasSize(2)
                                .allMatch(Visit::hasTimeSlot)
                );
    }
}