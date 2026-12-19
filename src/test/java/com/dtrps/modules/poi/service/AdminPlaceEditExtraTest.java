package com.dtrps.modules.poi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.businessowner.repository.BusinessListingRepository;
import com.dtrps.modules.poi.dto.OpeningHourDto;
import com.dtrps.modules.poi.dto.PlaceDetails;
import com.dtrps.modules.poi.dto.PriceDto;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceImage;
import com.dtrps.modules.poi.entity.PlaceOpeningHour;
import com.dtrps.modules.poi.entity.PlacePrice;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.poi.repository.PlaceOpeningHourRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.poi.repository.PlaceRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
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
 * Unit test AdminPlaceEditService.replaceHours / setPrimaryImage / updatePrice / deletePrice —
 * sheet Poi, UTC050–UTC062 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class AdminPlaceEditExtraTest {
  private static final Instant NOW = Instant.parse("2026-11-19T03:00:00Z");
  private static final Long ADMIN_ID = 1L;
  private static final Long PLACE_ID = 101L;

  @Mock private PlaceRepository places;
  @Mock private PlaceImageRepository images;
  @Mock private PlacePriceRepository prices;
  @Mock private PlaceOpeningHourRepository hours;
  @Mock private BusinessListingRepository listings;
  @Mock private PlaceDetailsService placeDetails;
  @Mock private PlaceReferenceResolver references;
  @Mock private AdminPlaceService catalogue;
  @Mock private AuditService auditService;

  private AdminPlaceEditService service;
  private Place place;

  @BeforeEach
  void setUp() {
    service =
        new AdminPlaceEditService(
            places,
            images,
            prices,
            hours,
            listings,
            placeDetails,
            references,
            catalogue,
            auditService,
            Clock.fixed(NOW, ZoneOffset.UTC));
    place = new Place();
    place.setPlaceId(PLACE_ID);
    place.setName("Bảo tàng Chăm");
    place.setStatus("ACTIVE");
    lenient().when(places.findById(PLACE_ID)).thenReturn(Optional.of(place));
  }

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  private static List<OpeningHourDto> days(int count) {
    return IntStream.rangeClosed(1, count)
        .mapToObj(day -> new OpeningHourDto(day, "08:00", "17:00", false))
        .toList();
  }

  private void normalizedAs(List<OpeningHourDto> hoursList) {
    when(placeDetails.normalize(any(), any(), any()))
        .thenReturn(new PlaceDetails(hoursList, List.of(), List.of()));
  }

  private PlaceImage image(long id, boolean primary) {
    PlaceImage image = new PlaceImage();
    image.setImageId(id);
    image.setPlace(place);
    image.setIsPrimary(primary);
    return image;
  }

  private PlacePrice price(long id) {
    PlacePrice price = new PlacePrice();
    price.setPriceId(id);
    price.setPlace(place);
    price.setPriceType("ADULT");
    price.setAmount(new BigDecimal("50000"));
    price.setCurrency("VND");
    return price;
  }

  @Nested
  @DisplayName("replaceHours")
  class ReplaceHours {
    @Test
    @DisplayName("UTC050 Full week (7 days) → old hours deleted, 7 rows saved, change audited")
    void fullWeek() {
      normalizedAs(days(7));

      service.replaceHours(ADMIN_ID, PLACE_ID, days(7));

      verify(hours).deleteByPlaceId(PLACE_ID);
      verify(hours, times(7)).save(any(PlaceOpeningHour.class));
      verify(auditService).record(eq(ADMIN_ID), anyString(), anyString(), eq(PLACE_ID));
    }

    @Test
    @DisplayName("UTC051 Empty list → all opening hours cleared, nothing saved")
    void emptyClearsHours() {
      normalizedAs(List.of());

      service.replaceHours(ADMIN_ID, PLACE_ID, List.of());

      verify(hours).deleteByPlaceId(PLACE_ID);
      verify(hours, never()).save(any(PlaceOpeningHour.class));
    }

    @Test
    @DisplayName("UTC052 Only 6 days given → 400 (must send all 7 days), old hours kept")
    void partialWeekRejected() {
      normalizedAs(days(6));

      ApiException ex = error(() -> service.replaceHours(ADMIN_ID, PLACE_ID, days(6)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
      verify(hours, never()).deleteByPlaceId(PLACE_ID);
    }

    @Test
    @DisplayName("UTC053 Place owned by a partner → 409, admin cannot edit it")
    void partnerOwnedPlace() {
      when(listings.existsByPlacePlaceId(PLACE_ID)).thenReturn(true);

      ApiException ex = error(() -> service.replaceHours(ADMIN_ID, PLACE_ID, days(7)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("UTC054 Place id does not exist → 404")
    void placeNotFound() {
      ApiException ex = error(() -> service.replaceHours(ADMIN_ID, 404L, days(7)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("setPrimaryImage")
  class SetPrimaryImage {
    @Test
    @DisplayName("UTC055 Choose a non-primary photo → previous cover cleared, this photo becomes the cover")
    void changesCover() {
      PlaceImage target = image(2, false);
      when(images.findByImageIdAndPlacePlaceId(2L, PLACE_ID)).thenReturn(Optional.of(target));

      service.setPrimaryImage(ADMIN_ID, PLACE_ID, 2L);

      verify(images).clearPrimary(PLACE_ID);
      assertThat(target.getIsPrimary()).isTrue();
    }

    @Test
    @DisplayName("UTC056 Photo already the cover → nothing cleared, still succeeds")
    void alreadyPrimary() {
      when(images.findByImageIdAndPlacePlaceId(1L, PLACE_ID))
          .thenReturn(Optional.of(image(1, true)));

      service.setPrimaryImage(ADMIN_ID, PLACE_ID, 1L);

      verify(images, never()).clearPrimary(PLACE_ID);
    }

    @Test
    @DisplayName("UTC057 Photo id belongs to another place → 404")
    void imageOfAnotherPlace() {
      ApiException ex = error(() -> service.setPrimaryImage(ADMIN_ID, PLACE_ID, 99L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("updatePrice / deletePrice")
  class Prices {
    @Test
    @DisplayName("UTC058 Update price type \" child \" with no currency → type upper-cased and trimmed, currency VND")
    void updatesPrice() {
      PlacePrice existing = price(5);
      when(prices.findByPriceIdAndPlacePlaceId(5L, PLACE_ID)).thenReturn(Optional.of(existing));

      service.updatePrice(
          ADMIN_ID, PLACE_ID, 5L, new PriceDto(" child ", new BigDecimal("30000"), null, null));

      assertThat(existing.getPriceType()).isEqualTo("CHILD");
      assertThat(existing.getAmount()).isEqualByComparingTo("30000");
      assertThat(existing.getCurrency()).isEqualTo("VND");
    }

    @Test
    @DisplayName("UTC059 Price id belongs to another place → 404, nothing changed")
    void updateNotFound() {
      ApiException ex =
          error(
              () ->
                  service.updatePrice(
                      ADMIN_ID, PLACE_ID, 99L, new PriceDto("ADULT", BigDecimal.ONE, "VND", null)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC060 Delete an existing price → removed and the change audited")
    void deletesPrice() {
      PlacePrice existing = price(5);
      when(prices.findByPriceIdAndPlacePlaceId(5L, PLACE_ID)).thenReturn(Optional.of(existing));

      service.deletePrice(ADMIN_ID, PLACE_ID, 5L);

      verify(prices).delete(existing);
      verify(auditService).record(eq(ADMIN_ID), anyString(), anyString(), eq(PLACE_ID), eq("Xoá giá"));
    }

    @Test
    @DisplayName("UTC061 Delete a price id that does not exist → 404")
    void deleteNotFound() {
      ApiException ex = error(() -> service.deletePrice(ADMIN_ID, PLACE_ID, 99L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC062 Partner-owned place → price cannot be deleted by admin (409)")
    void deleteOnPartnerPlace() {
      when(listings.existsByPlacePlaceId(PLACE_ID)).thenReturn(true);

      ApiException ex = error(() -> service.deletePrice(ADMIN_ID, PLACE_ID, 5L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
      verify(prices, never()).delete(any(PlacePrice.class));
    }
  }
}
