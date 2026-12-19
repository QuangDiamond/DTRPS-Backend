package com.dtrps.modules.itinerary.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.ItineraryItemDtos;
import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.ItineraryDayRepository;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.TravelPlanRepository;
import com.dtrps.modules.itinerary.repository.TripDayProgressRepository;
import com.dtrps.modules.itinerary.repository.TripProgressRepository;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.poi.repository.TransportModeRepository;
import com.dtrps.modules.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

/**
 * Unit test ItineraryItemService.list / create / update / delete — sheet Itinerary,
 * UTC085–UTC102 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class ItineraryItemServiceTest {
  private static final Long USER_ID = 10L;
  private static final Long OTHER_USER_ID = 99L;
  private static final Long PLAN_ID = 1L;
  private static final Long DAY_ID = 5L;

  @Mock private ItineraryDayRepository days;
  @Mock private ItineraryItemRepository items;
  @Mock private TravelPlanRepository plans;
  @Mock private TripProgressRepository tripProgress;
  @Mock private TripDayProgressRepository dayProgress;
  @Mock private PlaceRepository places;
  @Mock private TransportModeRepository transports;
  @Mock private EntityManager entityManager;

  private ItineraryItemService service;
  private ItineraryDay day;
  private TravelPlan plan;
  private Place place;

  @BeforeEach
  void setUp() {
    service =
        new ItineraryItemService(
            days, items, plans, tripProgress, dayProgress, places, transports, entityManager);
    User owner = new User();
    owner.setUserId(USER_ID);
    plan = new TravelPlan();
    plan.setPlanId(PLAN_ID);
    plan.setUser(owner);
    plan.setStatus("PLANNED");
    Itinerary itinerary = new Itinerary();
    itinerary.setPlan(plan);
    itinerary.setStatus("ACTIVE");
    day = new ItineraryDay();
    day.setDayId(DAY_ID);
    day.setItinerary(itinerary);
    place = new Place();
    place.setPlaceId(7L);
    place.setName("Bà Nà Hills");
    place.setStatus("ACTIVE");
    lenient().when(days.findById(DAY_ID)).thenReturn(Optional.of(day));
    lenient().when(days.lockByDayId(DAY_ID)).thenReturn(Optional.of(day));
    lenient().when(plans.lockById(PLAN_ID)).thenReturn(Optional.of(plan));
    lenient().when(places.findById(7L)).thenReturn(Optional.of(place));
    lenient().when(items.saveAndFlush(any(ItineraryItem.class))).thenAnswer(c -> c.getArgument(0));
  }

  private ItineraryItem item(long id, int order) {
    ItineraryItem item = new ItineraryItem();
    item.setItemId(id);
    item.setItemOrder(order);
    item.setDay(day);
    item.setPlace(place);
    item.setStatus("PLANNED");
    return item;
  }

  private static ItineraryItemDtos.CreateRequest create(LocalTime start, LocalTime end) {
    return new ItineraryItemDtos.CreateRequest(7L, start, end, null, null, null, null);
  }

  private static ItineraryItemDtos.UpdateRequest update(
      Long placeId, LocalTime start, LocalTime end, String status) {
    return new ItineraryItemDtos.UpdateRequest(placeId, start, end, null, null, null, null, status);
  }

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  @Nested
  @DisplayName("list")
  class ListItems {
    @Test
    @DisplayName("UTC085 Owner reads a day with 2 activities → both returned in the stored order")
    void ownerSeesActivities() {
      when(items.findOrderedByDayId(DAY_ID)).thenReturn(List.of(item(1, 1), item(2, 2)));

      List<ItineraryItemDtos.ItemResponse> result = service.list(USER_ID, DAY_ID);

      assertThat(result).extracting(ItineraryItemDtos.ItemResponse::itemId).containsExactly(1L, 2L);
      assertThat(result.get(0).placeName()).isEqualTo("Bà Nà Hills");
    }

    @Test
    @DisplayName("UTC086 Day of another traveller → 404 (existence not revealed)")
    void otherUsersDay() {
      ApiException ex = error(() -> service.list(OTHER_USER_ID, DAY_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC087 Day id does not exist → 404")
    void dayNotFound() {
      ApiException ex = error(() -> service.list(USER_ID, 404L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("create")
  class Create {
    @Test
    @DisplayName("UTC088 Day has 2 activities → new one is appended with order 3 and status PLANNED")
    void appendsAtTheEnd() {
      when(items.findMaxOrderByDayId(DAY_ID)).thenReturn(2);

      ItineraryItemDtos.ItemResponse response =
          service.create(USER_ID, DAY_ID, create(LocalTime.of(9, 0), LocalTime.of(10, 0)));

      assertThat(response.itemOrder()).isEqualTo(3);
      assertThat(response.status()).isEqualTo("PLANNED");
      assertThat(response.placeId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("UTC089 End time equal to start time → 400, nothing saved")
    void endNotAfterStart() {
      ApiException ex =
          error(
              () ->
                  service.create(USER_ID, DAY_ID, create(LocalTime.of(9, 0), LocalTime.of(9, 0))));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
      verify(items, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("UTC090 Place is not ACTIVE (DRAFT) → 400")
    void placeNotActive() {
      place.setStatus("DRAFT");
      when(items.findMaxOrderByDayId(DAY_ID)).thenReturn(0);

      ApiException ex = error(() -> service.create(USER_ID, DAY_ID, create(null, null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("UTC091 Place id does not exist → 404")
    void placeNotFound() {
      when(items.findMaxOrderByDayId(DAY_ID)).thenReturn(0);
      ItineraryItemDtos.CreateRequest request =
          new ItineraryItemDtos.CreateRequest(404L, null, null, null, null, null, null);

      ApiException ex = error(() -> service.create(USER_ID, DAY_ID, request));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC092 Itinerary is not ACTIVE (old version) → 409")
    void itineraryNotActive() {
      day.getItinerary().setStatus("ARCHIVED");

      ApiException ex = error(() -> service.create(USER_ID, DAY_ID, create(null, null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("UTC093 Day already IN_PROGRESS → 409, activity cannot be added")
    void dayAlreadyStarted() {
      when(dayProgress.existsByDayDayIdAndStatusIn(DAY_ID, Set.of("IN_PROGRESS", "COMPLETED")))
          .thenReturn(true);

      ApiException ex = error(() -> service.create(USER_ID, DAY_ID, create(null, null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
    }
  }

  @Nested
  @DisplayName("update")
  class Update {
    @Test
    @DisplayName("UTC094 New times and status SKIPPED → activity updated, order unchanged")
    void updatesFields() {
      ItineraryItem existing = item(3, 2);
      when(items.findById(3L)).thenReturn(Optional.of(existing));

      ItineraryItemDtos.ItemResponse response =
          service.update(
              USER_ID, DAY_ID, 3L, update(null, LocalTime.of(14, 0), LocalTime.of(15, 30), "SKIPPED"));

      assertThat(response.startTime()).isEqualTo(LocalTime.of(14, 0));
      assertThat(response.status()).isEqualTo("SKIPPED");
      assertThat(response.itemOrder()).isEqualTo(2);
    }

    @Test
    @DisplayName("UTC095 Unknown status \"DONE\" → 400")
    void invalidStatus() {
      when(items.findById(3L)).thenReturn(Optional.of(item(3, 1)));

      ApiException ex = error(() -> service.update(USER_ID, DAY_ID, 3L, update(null, null, null, "DONE")));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("UTC096 Activity belongs to another day → 404")
    void itemOfAnotherDay() {
      ItineraryItem foreign = item(3, 1);
      ItineraryDay otherDay = new ItineraryDay();
      otherDay.setDayId(77L);
      foreign.setDay(otherDay);
      when(items.findById(3L)).thenReturn(Optional.of(foreign));

      ApiException ex = error(() -> service.update(USER_ID, DAY_ID, 3L, update(null, null, null, null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC097 End before start → 400")
    void endBeforeStart() {
      when(items.findById(3L)).thenReturn(Optional.of(item(3, 1)));

      ApiException ex =
          error(
              () ->
                  service.update(
                      USER_ID,
                      DAY_ID,
                      3L,
                      update(null, LocalTime.of(10, 0), LocalTime.of(9, 0), null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("UTC098 Plan already COMPLETED → 409, activity cannot be edited")
    void planCompleted() {
      plan.setStatus("COMPLETED");

      ApiException ex = error(() -> service.update(USER_ID, DAY_ID, 3L, update(null, null, null, null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
    }
  }

  @Nested
  @DisplayName("delete")
  class Delete {
    @Test
    @DisplayName("UTC099 Delete the first of 3 activities → remaining two are renumbered 1 and 2")
    void renumbersRemaining() {
      ItineraryItem first = item(1, 1);
      ItineraryItem second = item(2, 2);
      ItineraryItem third = item(3, 3);
      when(items.findById(1L)).thenReturn(Optional.of(first));
      when(items.countActivityProgressForItem(1L)).thenReturn(0L);
      when(items.findOrderedByDayId(DAY_ID)).thenReturn(List.of(second, third));
      when(items.updateOrder(anyLong(), anyInt())).thenReturn(1);

      service.delete(USER_ID, DAY_ID, 1L);

      verify(items).delete(first);
      verify(items).updateOrder(2L, 1);
      verify(items).updateOrder(3L, 2);
    }

    @Test
    @DisplayName("UTC100 Activity already has tracking progress → 409, not deleted")
    void hasProgress() {
      when(items.findById(1L)).thenReturn(Optional.of(item(1, 1)));
      when(items.countActivityProgressForItem(1L)).thenReturn(1L);

      ApiException ex = error(() -> service.delete(USER_ID, DAY_ID, 1L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
      verify(items, never()).delete(any(ItineraryItem.class));
    }

    @Test
    @DisplayName("UTC101 Delete the only activity of the day → deleted, no renumbering needed")
    void lastActivity() {
      ItineraryItem only = item(1, 1);
      when(items.findById(1L)).thenReturn(Optional.of(only));
      when(items.findOrderedByDayId(DAY_ID)).thenReturn(List.of());

      service.delete(USER_ID, DAY_ID, 1L);

      verify(items).delete(only);
      verify(items, never()).updateOrder(anyLong(), anyInt());
    }

    @Test
    @DisplayName("UTC102 Activity id not found → 404")
    void itemNotFound() {
      ApiException ex = error(() -> service.delete(USER_ID, DAY_ID, 404L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }
}
