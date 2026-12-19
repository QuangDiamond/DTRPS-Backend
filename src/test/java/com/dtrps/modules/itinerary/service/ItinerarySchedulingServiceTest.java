package com.dtrps.modules.itinerary.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.dtrps.modules.itinerary.entity.PlanPlace;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.service.ItinerarySchedulingService.Schedule;
import com.dtrps.modules.itinerary.service.ItinerarySchedulingService.Visit;
import com.dtrps.modules.maps.service.GoongGateway;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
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
        GoongGateway gateway = (path, params) -> {
            assertThat(path).isEqualTo("/v2/distancematrix");

            var result = JsonNodeFactory.instance.objectNode();
            var rows = result.putArray("rows");

            for (String origin : params.get("origins").split("[|]")) {
                var elements = rows.addObject().putArray("elements");

                for (String destination : params.get("destinations").split("[|]")) {
                    var element = elements.addObject().put("status", "OK");

                    boolean same = origin.equals(destination);

                    element.putObject("duration")
                            .put("value", same ? 0 : minutes * 60);

                    element.putObject("distance")
                            .put("value", same ? 0 : minutes * 400);
                }
            }

            return result;
        };

        return new ItinerarySchedulingService(
                openingHours,
                prices,
                new TravelDistanceMatrixService(gateway)
        );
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
}