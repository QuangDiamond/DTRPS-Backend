package com.dtrps.modules.itinerary.service;



import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.ItineraryDayRepository;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.ItineraryRepository;
import com.dtrps.modules.itinerary.repository.PlanPlaceRepository;
import com.dtrps.modules.itinerary.repository.TravelPlanRepository;
import com.dtrps.modules.itinerary.repository.TripDayProgressRepository;
import com.dtrps.modules.itinerary.repository.TripProgressRepository;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.user.entity.User;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ItineraryEditServiceTest {

    private final TravelPlanRepository plans =
            mock(TravelPlanRepository.class);

    private final ItineraryRepository itineraries =
            mock(ItineraryRepository.class);

    private final ItineraryDayRepository days =
            mock(ItineraryDayRepository.class);

    private final ItineraryItemRepository items =
            mock(ItineraryItemRepository.class);

    private final ItineraryEditService service =
            new ItineraryEditService(
                    plans,
                    itineraries,
                    days,
                    items,
                    mock(TripProgressRepository.class),
                    mock(TripDayProgressRepository.class),
                    mock(PlanPlaceRepository.class),
                    mock(PlaceRepository.class),
                    mock(PlaceOpeningHourRepository.class),
                    mock(PlacePriceRepository.class),
                    new TravelDistanceMatrixService(null)
            );

    private final ItineraryDay day = new ItineraryDay();

    @BeforeEach
    void prepareDay() {
        var user = new User();
        user.setUserId(1L);

        var plan = new TravelPlan();
        plan.setPlanId(2L);
        plan.setUser(user);
        plan.setStartDate(LocalDate.of(2026, 12, 1));

        var itinerary = new Itinerary();
        itinerary.setItineraryId(3L);

        day.setDayId(4L);
        day.setDayNumber(1);

        when(plans.lockById(2L))
                .thenReturn(Optional.of(plan));

        when(itineraries
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        2L, "ACTIVE"
                ))
                .thenReturn(Optional.of(itinerary));

        when(days.findByItineraryItineraryIdOrderByDayNumberAsc(3L))
                .thenReturn(List.of(day));

        when(days.lockByDayId(4L))
                .thenReturn(Optional.of(day));
    }

    private ItineraryItem stop(long id, Integer startHour) {
        var place = new Place();

        place.setPlaceId(id);
        place.setLatitude(21.0 + id * 0.001);
        place.setLongitude(105.85);

        var item = new ItineraryItem();

        item.setItemId(id);
        item.setPlace(place);
        item.setDay(day);

        if (startHour != null) {
            item.setStartTime(LocalTime.of(startHour, 0));
            item.setEndTime(LocalTime.of(startHour + 1, 0));
        }

        return item;
    }

    private void editTime(long itemId) {
        service.edit(
                1L,
                2L,
                new ItineraryEditService.EditRequest(
                        3L,
                        itemId,
                        null,
                        LocalTime.of(13, 0),
                        LocalTime.of(14, 0),
                        null
                )
        );
    }

    @Test
    void editsSkipUnscheduledRowsAndClearTheirStaleTravel() {

        var first = stop(10L, 9);

        var pending = stop(11L, null);
        pending.getPlace().setLatitude(null);
        pending.setTravelTimeMinutes(90);
        pending.setTravelDistanceMeters(12000L);

        var last = stop(12L, 12);

        when(items.findOrderedByDayId(4L))
                .thenReturn(List.of(first, pending, last));

        editTime(12L);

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

    @Test
    void assigningTimeToUnknownPlaceDoesNotRecreateFakeMinutes() {

        var first = stop(10L, 9);

        var pending = stop(11L, null);
        pending.getPlace().setLongitude(null);

        pending.setNotes(
                "Ghi chú riêng\n[Cảnh báo lịch trình] Chưa có giờ"
        );

        when(items.findOrderedByDayId(4L))
                .thenReturn(List.of(first, pending));

        editTime(11L);

        assertThat(pending.getStartTime())
                .isEqualTo(LocalTime.of(13, 0));

        assertThat(pending.getEndTime())
                .isEqualTo(LocalTime.of(14, 0));

        assertThat(pending.getTravelTimeMinutes())
                .isNull();

        assertThat(pending.getTravelDistanceMeters())
                .isNull();

        assertThat(pending.getNotes())
                .contains("Ghi chú riêng", "Thiếu tọa độ")
                .doesNotContain("90 phút", "Chưa có giờ");

        assertThat(day.getNotes()).isNull();
    }
}