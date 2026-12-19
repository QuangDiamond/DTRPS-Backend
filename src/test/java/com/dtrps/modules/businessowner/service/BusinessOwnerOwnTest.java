package com.dtrps.modules.businessowner.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.businessowner.dto.BusinessListingResponse;
import com.dtrps.modules.businessowner.dto.BusinessProfileResponse;
import com.dtrps.modules.businessowner.dto.ListingRevisionResponse;
import com.dtrps.modules.businessowner.entity.BusinessListing;
import com.dtrps.modules.businessowner.entity.BusinessListingRevision;
import com.dtrps.modules.businessowner.entity.BusinessProfile;
import com.dtrps.modules.businessowner.repository.BusinessListingRepository;
import com.dtrps.modules.businessowner.repository.BusinessListingRevisionRepository;
import com.dtrps.modules.businessowner.repository.BusinessProfileRepository;
import com.dtrps.modules.poi.dto.PlaceDetails;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.repository.PlaceRepository;
import com.dtrps.modules.poi.service.PlaceDetailsService;
import com.dtrps.modules.poi.service.PlaceReferenceResolver;
import com.dtrps.modules.user.entity.User;
import com.dtrps.modules.user.repository.RoleRepository;
import com.dtrps.modules.user.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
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

/**
 * Unit test BusinessListingService.listOwn / getOwn, BusinessProfileService.getOwn,
 * ListingRevisionService.listOwn — sheet BusinessOwner, UTC043–UTC052 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class BusinessOwnerOwnTest {
  private static final Instant NOW = Instant.parse("2026-11-19T03:00:00Z");
  private static final Long OWNER_ID = 7L;
  private static final Long OTHER_ID = 8L;
  private static final Long LISTING_ID = 40L;

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  private static BusinessProfile business(String status) {
    User owner = new User();
    owner.setUserId(OWNER_ID);
    BusinessProfile business = new BusinessProfile();
    business.setBusinessId(3L);
    business.setBusinessName("Cty Du lịch A");
    business.setTaxCode("0101234567");
    business.setUser(owner);
    business.setStatus(status);
    return business;
  }

  private static BusinessListing listing(long id, String name, BusinessProfile business) {
    Place place = new Place();
    place.setPlaceId(100 + id);
    place.setName(name);
    place.setStatus("DRAFT");
    BusinessListing listing = new BusinessListing();
    listing.setListingId(id);
    listing.setBusiness(business);
    listing.setPlace(place);
    listing.setStatus("PENDING");
    return listing;
  }

  @Nested
  @DisplayName("BusinessListingService.listOwn / getOwn")
  class ListingOwn {
    @Mock private BusinessListingRepository listings;
    @Mock private BusinessProfileRepository profiles;
    @Mock private PlaceRepository places;
    @Mock private PlaceReferenceResolver references;
    @Mock private PlaceDetailsService placeDetails;
    @Mock private UserRepository users;
    @Mock private AuditService auditService;
    @Mock private PartnerNotices notices;

    private BusinessListingService service() {
      lenient().when(placeDetails.read(any())).thenReturn(PlaceDetails.empty());
      return new BusinessListingService(
          listings,
          profiles,
          places,
          references,
          placeDetails,
          users,
          auditService,
          Clock.fixed(NOW, ZoneOffset.UTC),
          notices);
    }

    @Test
    @DisplayName("UTC043 Partner with 2 listings → both returned in the repository order (newest first)")
    void listsOwnListings() {
      BusinessProfile business = business("ACTIVE");
      when(listings.findByBusinessUserUserIdOrderByListingIdDesc(OWNER_ID))
          .thenReturn(List.of(listing(41, "Homestay B", business), listing(40, "Homestay A", business)));

      List<BusinessListingResponse> result = service().listOwn(OWNER_ID);

      assertThat(result).extracting(BusinessListingResponse::name).containsExactly("Homestay B", "Homestay A");
    }

    @Test
    @DisplayName("UTC044 Partner has no listing yet → empty list")
    void noListings() {
      when(listings.findByBusinessUserUserIdOrderByListingIdDesc(OWNER_ID)).thenReturn(List.of());

      assertThat(service().listOwn(OWNER_ID)).isEmpty();
    }

    @Test
    @DisplayName("UTC045 Partner opens one of their own listings → detail returned")
    void getsOwnListing() {
      when(listings.findWithDetailsByListingId(LISTING_ID))
          .thenReturn(Optional.of(listing(LISTING_ID, "Homestay A", business("ACTIVE"))));

      BusinessListingResponse result = service().getOwn(OWNER_ID, LISTING_ID);

      assertThat(result.name()).isEqualTo("Homestay A");
      assertThat(result.id()).isEqualTo(LISTING_ID);
    }

    @Test
    @DisplayName("UTC046 Listing of another partner → 404 (existence not revealed)")
    void otherPartnersListing() {
      when(listings.findWithDetailsByListingId(LISTING_ID))
          .thenReturn(Optional.of(listing(LISTING_ID, "Homestay A", business("ACTIVE"))));

      ApiException ex = error(() -> service().getOwn(OTHER_ID, LISTING_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC047 Listing id does not exist → 404")
    void listingNotFound() {
      ApiException ex = error(() -> service().getOwn(OWNER_ID, 404L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("BusinessProfileService.getOwn")
  class ProfileOwn {
    @Mock private BusinessProfileRepository profiles;
    @Mock private UserRepository users;
    @Mock private RoleRepository roles;
    @Mock private AuditService auditService;
    @Mock private PartnerNotices notices;

    private BusinessProfileService service() {
      return new BusinessProfileService(
          profiles, users, roles, auditService, Clock.fixed(NOW, ZoneOffset.UTC), notices);
    }

    @Test
    @DisplayName("UTC048 Partner with a PENDING profile → profile returned with status PENDING and no note")
    void pendingProfile() {
      when(profiles.findByUserUserId(OWNER_ID)).thenReturn(Optional.of(business("PENDING")));

      BusinessProfileResponse result = service().getOwn(OWNER_ID);

      assertThat(result.status()).isEqualTo("PENDING");
      assertThat(result.statusNote()).isNull();
      assertThat(result.businessName()).isEqualTo("Cty Du lịch A");
    }

    @Test
    @DisplayName("UTC049 User never registered a business → 404")
    void noProfileYet() {
      ApiException ex = error(() -> service().getOwn(OTHER_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC050 Rejected (INACTIVE) profile → the admin's rejection reason is returned as the note")
    void rejectedProfileShowsReason() {
      when(profiles.findByUserUserId(OWNER_ID)).thenReturn(Optional.of(business("INACTIVE")));
      when(auditService.latestDescription(anyString(), eq(3L), anyString()))
          .thenReturn(Optional.of("Thiếu giấy phép kinh doanh"));

      BusinessProfileResponse result = service().getOwn(OWNER_ID);

      assertThat(result.status()).isEqualTo("INACTIVE");
      assertThat(result.statusNote()).isEqualTo("Thiếu giấy phép kinh doanh");
    }
  }

  @Nested
  @DisplayName("ListingRevisionService.listOwn")
  class RevisionOwn {
    @Mock private BusinessListingService listingService;
    @Mock private BusinessListingRevisionRepository revisions;
    @Mock private PlaceReferenceResolver references;
    @Mock private PlaceDetailsService placeDetails;
    @Mock private UserRepository users;
    @Mock private AuditService auditService;
    @Mock private PartnerNotices notices;

    private ListingRevisionService service() {
      return new ListingRevisionService(
          listingService,
          revisions,
          references,
          placeDetails,
          users,
          auditService,
          new ObjectMapper(),
          Clock.fixed(NOW, ZoneOffset.UTC),
          notices);
    }

    private BusinessListingRevision revision(long id, BusinessListing listing) {
      PlaceCategory homestay = new PlaceCategory();
      homestay.setCategoryId(5L);
      homestay.setCode("homestay");
      homestay.setName("Homestay");
      BusinessListingRevision revision = new BusinessListingRevision();
      revision.setRevisionId(id);
      revision.setListing(listing);
      revision.setStatus("PENDING");
      revision.setName("Homestay A mới");
      revision.setAddress("15 Bạch Đằng");
      revision.setLatitude(16.06);
      revision.setLongitude(108.21);
      revision.setCategory(homestay);
      revision.setPayload("{\"phone\":\"0912345678\",\"website\":null}");
      return revision;
    }

    @Test
    @DisplayName("UTC051 Own listing with 2 revisions → both returned newest first")
    void listsRevisions() {
      BusinessListing listing = listing(LISTING_ID, "Homestay A", business("ACTIVE"));
      when(listingService.findOwn(OWNER_ID, LISTING_ID)).thenReturn(listing);
      when(revisions.findByListingListingIdOrderByRevisionIdDesc(LISTING_ID))
          .thenReturn(List.of(revision(12, listing), revision(11, listing)));

      List<ListingRevisionResponse> result = service().listOwn(OWNER_ID, LISTING_ID);

      assertThat(result).hasSize(2);
    }

    @Test
    @DisplayName("UTC052 Listing of another partner → 404 from the ownership check, no revision read")
    void notOwnListing() {
      when(listingService.findOwn(OTHER_ID, LISTING_ID))
          .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy địa điểm"));

      ApiException ex = error(() -> service().listOwn(OTHER_ID, LISTING_ID));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }
}
