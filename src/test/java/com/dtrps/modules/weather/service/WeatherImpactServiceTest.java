package com.dtrps.modules.weather.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.modules.itinerary.dto.ItineraryItemDtos;
import com.dtrps.modules.itinerary.entity.Itinerary;
import com.dtrps.modules.itinerary.entity.ItineraryDay;
import com.dtrps.modules.itinerary.entity.ItineraryItem;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.ItineraryDayRepository;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.ItineraryRepository;
import com.dtrps.modules.itinerary.service.ItineraryItemService;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.user.entity.User;
import com.dtrps.modules.weather.config.WeatherProperties;
import com.dtrps.modules.weather.dto.WeatherDtos;
import com.dtrps.modules.weather.dto.WeatherImpactDtos;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit test WeatherImpactService — tìm theo quy tắc nghiệp vụ, đợt 14/12/2026. */
@ExtendWith(MockitoExtension.class)
class WeatherImpactServiceTest {
  private static final Long USER_ID = 10L;
  private static final Long ITINERARY_ID = 3L;
  private static final LocalDate START = LocalDate.of(2026, 12, 20);
  private static final WeatherProperties PROPERTIES =
      new WeatherProperties(null, null, 70, 7.6, List.of(65, 67, 82, 95, 96, 99), null);

  @Mock private ItineraryRepository itineraryRepository;
  @Mock private ItineraryDayRepository dayRepository;
  @Mock private ItineraryItemRepository itemRepository;
  @Mock private ItineraryItemService itemService;
  @Mock private PlaceRepository placeRepository;
  @Mock private WeatherService weatherService;

  private WeatherImpactService service;
  private ItineraryDay day1;
  private ItineraryDay day2;
  private ItineraryItem item;

  @BeforeEach
  void setUp() {
    service =
        new WeatherImpactService(
            itineraryRepository, dayRepository, itemRepository, itemService, placeRepository,
            weatherService, PROPERTIES);
    User owner = new User();
    owner.setUserId(USER_ID);
    TravelPlan plan = new TravelPlan();
    plan.setUser(owner);
    plan.setStartDate(START);
    Itinerary itinerary = new Itinerary();
    itinerary.setItineraryId(ITINERARY_ID);
    itinerary.setPlan(plan);
    day1 = new ItineraryDay();
    day1.setDayId(101L);
    day1.setDayNumber(1);
    day1.setItinerary(itinerary);
    day2 = new ItineraryDay();
    day2.setDayId(102L);
    day2.setDayNumber(2);
    day2.setItinerary(itinerary);
    PlaceCategory outdoor = new PlaceCategory();
    outdoor.setIsOutdoor(true);
    Place place = new Place();
    place.setPlaceId(50L);
    place.setName("Hồ Xuân Hương");
    place.setCategory(outdoor);
    item = new ItineraryItem();
    item.setItemId(900L);
    item.setDay(day1);
    item.setPlace(place);
    item.setStartTime(LocalTime.of(9, 30));
    item.setEndTime(LocalTime.of(10, 30));
    when(itineraryRepository.findById(ITINERARY_ID)).thenReturn(Optional.of(itinerary));
  }

  private static WeatherDtos.HourlyForecast hour(LocalDate date, int h, int weatherCode) {
    return new WeatherDtos.HourlyForecast(
        date, LocalTime.of(h, 0), new BigDecimal("24"), weatherCode, "x", 10,
        BigDecimal.ZERO, BigDecimal.ONE);
  }

  @Test
  @DisplayName("UTC0xx CHANGE_DAY chỉ gửi newEndTime=11:30 → hoạt động mới phải kết thúc lúc 11:30")
  void changeDay_usesRequestedEndTime() {
    when(itemRepository.findById(900L)).thenReturn(Optional.of(item));
    when(dayRepository.findByItineraryItineraryIdOrderByDayNumberAsc(ITINERARY_ID))
        .thenReturn(List.of(day1, day2));

    service.apply(
        USER_ID,
        ITINERARY_ID,
        new WeatherImpactDtos.ApplyRequest(
            900L, "CHANGE_DAY", START.plusDays(1), null, LocalTime.of(11, 30), null));

    ArgumentCaptor<ItineraryItemDtos.CreateRequest> created =
        ArgumentCaptor.forClass(ItineraryItemDtos.CreateRequest.class);
    verify(itemService).create(eq(USER_ID), eq(102L), created.capture());
    assertThat(created.getValue().startTime()).isEqualTo(LocalTime.of(9, 30));
    assertThat(created.getValue().endTime()).isEqualTo(LocalTime.of(11, 30));
  }

  @Test
  @DisplayName("UTC0xx Hoạt động 09:30–10:30, giông bão từ 09:00 đến 10:00 → phải bị cảnh báo")
  void evaluate_activityStartingOnHalfHour_countsTheStormHourItOverlaps() {
    when(dayRepository.findByItineraryItineraryIdOrderByDayNumberAsc(ITINERARY_ID))
        .thenReturn(List.of(day1));
    when(itemRepository.findOrderedByDayId(101L)).thenReturn(List.of(item));
    WeatherDtos.WeatherResponse forecast =
        new WeatherDtos.WeatherResponse(
            50L,
            List.of(),
            List.of(hour(START, 9, 95), hour(START, 10, 1), hour(START, 11, 1)),
            List.of(),
            false,
            null);
    org.mockito.Mockito.lenient()
        .when(weatherService.forecast(any(Place.class), any(LocalDate.class), any(LocalDate.class)))
        .thenReturn(forecast);

    WeatherImpactDtos.ImpactResponse response = service.evaluate(USER_ID, ITINERARY_ID);

    assertThat(response.impactedItems()).hasSize(1);
  }
}
