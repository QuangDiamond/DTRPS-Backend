package com.dtrps.modules.itinerary.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.PlanPlaceDtos;
import com.dtrps.modules.itinerary.dto.TripProgressDtos;
import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.PlanPlace;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.entity.TripProgress;
import com.dtrps.modules.itinerary.repository.ActivityProgressRepository;
import com.dtrps.modules.itinerary.repository.AdminTripRepository;
import com.dtrps.modules.itinerary.repository.ItineraryDayRepository;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.ItineraryRepository;
import com.dtrps.modules.itinerary.repository.PlanPlaceRepository;
import com.dtrps.modules.itinerary.repository.TravelPlanRepository;
import com.dtrps.modules.itinerary.repository.TripDayProgressRepository;
import com.dtrps.modules.itinerary.repository.TripFeedbackRepository;
import com.dtrps.modules.itinerary.repository.TripProgressRepository;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.poi.repository.PlaceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Unit test PlanPlaceService.list, TripProgressService.getProgress / setTripReminderService,
 * AdminTripService.destinations — sheet Itinerary, UTC103–UTC112 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class ItineraryLookupServicesTest {
  private static final Long USER_ID = 10L;
  private static final Long PLAN_ID = 1L;

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  private static Place place(long id, String name) {
    Place place = new Place();
    place.setPlaceId(id);
    place.setName(name);
    place.setStatus("ACTIVE");
    return place;
  }

  @Nested
  @DisplayName("PlanPlaceService.list")
  class PlanPlaceList {
    @Mock private TravelPlanRepository plans;
    @Mock private PlanPlaceRepository selected;
    @Mock private PlaceRepository places;
    @Mock private PlaceImageRepository images;
    @Mock private PlacePriceRepository prices;
    @Mock private TripProgressRepository tripProgress;

    private PlanPlaceService service() {
      return new PlanPlaceService(plans, selected, places, images, prices, tripProgress);
    }

    private PlanPlace selection(Place place) {
      PlanPlace row = new PlanPlace();
      row.setPlace(place);
      return row;
    }

    @Test
    @DisplayName("UTC103 Plan with 2 selected places → both returned, count 2, each marked selected")
    void returnsSelectedPlaces() {
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, USER_ID))
          .thenReturn(Optional.of(new TravelPlan()));
      when(selected.findByPlanPlanIdOrderByPriorityDescPlanPlaceIdAsc(PLAN_ID))
          .thenReturn(List.of(selection(place(7, "Bà Nà Hills")), selection(place(8, "Hội An"))));

      PlanPlaceDtos.SelectedResponse response = service().list(USER_ID, PLAN_ID);

      assertThat(response.planId()).isEqualTo(PLAN_ID);
      assertThat(response.count()).isEqualTo(2);
      assertThat(response.places())
          .extracting(PlanPlaceDtos.PlaceResponse::placeId)
          .containsExactly(7L, 8L);
      assertThat(response.places()).allMatch(PlanPlaceDtos.PlaceResponse::selected);
    }

    @Test
    @DisplayName("UTC104 Plan of another traveller → 404")
    void otherUsersPlan() {
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, 99L)).thenReturn(Optional.empty());

      ApiException ex = error(() -> service().list(99L, PLAN_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC105 Plan with no selected place → count 0 and empty list")
    void nothingSelected() {
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, USER_ID))
          .thenReturn(Optional.of(new TravelPlan()));
      when(selected.findByPlanPlanIdOrderByPriorityDescPlanPlaceIdAsc(PLAN_ID))
          .thenReturn(List.of());

      PlanPlaceDtos.SelectedResponse response = service().list(USER_ID, PLAN_ID);

      assertThat(response.count()).isZero();
      assertThat(response.places()).isEmpty();
    }
  }

  @Nested
  @DisplayName("TripProgressService")
  class Progress {
    @Mock private TravelPlanRepository plans;
    @Mock private ItineraryRepository itineraries;
    @Mock private ItineraryDayRepository days;
    @Mock private ItineraryItemRepository items;
    @Mock private TripProgressRepository progress;
    @Mock private TripDayProgressRepository dayProgress;
    @Mock private ActivityProgressRepository activityProgress;

    private TravelPlan plan;
    private Itinerary itinerary;
    private ItineraryDay day;

    private TripProgressService service() {
      plan = new TravelPlan();
      plan.setPlanId(PLAN_ID);
      plan.setStartDate(LocalDate.of(2026, 12, 20));
      itinerary = new Itinerary();
      itinerary.setItineraryId(3L);
      day = new ItineraryDay();
      day.setDayId(5L);
      day.setDayNumber(1);
      day.setTitle("Ngày 1");
      return new TripProgressService(
          plans, itineraries, days, items, progress, dayProgress, activityProgress);
    }

    @Test
    @DisplayName("UTC106 Trip not started yet → status NOT_STARTED, every day NOT_STARTED with its calendar date")
    void notStarted() {
      TripProgressService service = service();
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, USER_ID)).thenReturn(Optional.of(plan));
      when(itineraries.findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(PLAN_ID, "ACTIVE"))
          .thenReturn(Optional.of(itinerary));
      when(progress.findByItineraryItineraryId(3L)).thenReturn(Optional.empty());
      when(days.findByItineraryItineraryIdOrderByDayNumberAsc(3L)).thenReturn(List.of(day));

      TripProgressDtos.ProgressResponse response = service.getProgress(USER_ID, PLAN_ID);

      assertThat(response.status()).isEqualTo("NOT_STARTED");
      assertThat(response.progressId()).isNull();
      assertThat(response.days()).hasSize(1);
      assertThat(response.days().get(0).status()).isEqualTo("NOT_STARTED");
      assertThat(response.days().get(0).visitDate()).isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    @DisplayName("UTC107 Plan of another traveller → 404")
    void planNotFound() {
      TripProgressService service = service();
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, 99L)).thenReturn(Optional.empty());

      ApiException ex = error(() -> service.getProgress(99L, PLAN_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC108 Plan has no ACTIVE itinerary → 404")
    void noActiveItinerary() {
      TripProgressService service = service();
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, USER_ID)).thenReturn(Optional.of(plan));
      when(itineraries.findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(PLAN_ID, "ACTIVE"))
          .thenReturn(Optional.empty());

      ApiException ex = error(() -> service.getProgress(USER_ID, PLAN_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC109 Trip already IN_PROGRESS → saved status and progress id returned")
    void inProgress() {
      TripProgressService service = service();
      TripProgress saved = new TripProgress();
      saved.setProgressId(9L);
      saved.setStatus("IN_PROGRESS");
      when(plans.findByPlanIdAndUserUserId(PLAN_ID, USER_ID)).thenReturn(Optional.of(plan));
      when(itineraries.findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(PLAN_ID, "ACTIVE"))
          .thenReturn(Optional.of(itinerary));
      when(progress.findByItineraryItineraryId(3L)).thenReturn(Optional.of(saved));
      when(days.findByItineraryItineraryIdOrderByDayNumberAsc(3L)).thenReturn(List.of());

      TripProgressDtos.ProgressResponse response = service.getProgress(USER_ID, PLAN_ID);

      assertThat(response.progressId()).isEqualTo(9L);
      assertThat(response.status()).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("UTC110 Reminder service injected by Spring → stored and used for later reminders")
    void setTripReminderService() {
      TripProgressService service = service();
      TripReminderService reminder = mock(TripReminderService.class);

      service.setTripReminderService(reminder);

      assertThat(ReflectionTestUtils.getField(service, "tripReminderService")).isSameAs(reminder);
    }
  }

  @Nested
  @DisplayName("AdminTripService.destinations")
  class Destinations {
    @Mock private AdminTripRepository trips;
    @Mock private ItineraryDayRepository days;
    @Mock private TripDayProgressRepository dayProgress;
    @Mock private ActivityProgressRepository activityProgress;
    @Mock private TripFeedbackRepository feedback;
    @Mock private PlaceImageRepository images;

    private AdminTripService service() {
      return new AdminTripService(
          trips,
          days,
          dayProgress,
          activityProgress,
          feedback,
          images,
          Clock.fixed(Instant.parse("2026-12-19T03:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    @DisplayName("UTC111 Trips to Đà Nẵng and Hà Nội → distinct sorted destination list for the filter")
    void returnsDistinctDestinations() {
      when(trips.destinations()).thenReturn(List.of("Đà Nẵng", "Hà Nội"));

      assertThat(service().destinations()).containsExactly("Đà Nẵng", "Hà Nội");
    }

    @Test
    @DisplayName("UTC112 No trip created yet → empty list, no error")
    void noTrips() {
      when(trips.destinations()).thenReturn(List.of());

      assertThat(service().destinations()).isEmpty();
    }
  }
}
