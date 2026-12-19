package com.dtrps.modules.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.common.PageResponse;
import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.SystemSettingsService;
import com.dtrps.modules.advertisement.entity.Advertisement;
import com.dtrps.modules.advertisement.repository.AdvertisementRepository;
import com.dtrps.modules.businessowner.entity.BusinessListing;
import com.dtrps.modules.businessowner.entity.BusinessProfile;
import com.dtrps.modules.businessowner.repository.BusinessListingRepository;
import com.dtrps.modules.businessowner.repository.BusinessProfileRepository;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.payment.config.PayOsProperties;
import com.dtrps.modules.payment.dto.AdDtos;
import com.dtrps.modules.payment.entity.AdPackage;
import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.entity.Subscription;
import com.dtrps.modules.payment.repository.AdPackageRepository;
import com.dtrps.modules.payment.repository.PaymentIssueRepository;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.payment.repository.SubscriptionRenewalWindowRepository;
import com.dtrps.modules.payment.repository.SubscriptionRepository;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.user.entity.User;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Unit test PartnerAdService.activePackages / state / payments / paymentStatus — sheet Payment,
 * UTC076–UTC087 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class PartnerAdQueryTest {
  private static final Instant NOW = Instant.parse("2026-11-19T03:00:00Z");
  private static final Long PARTNER_ID = 7L;
  private static final Long OTHER_ID = 8L;
  private static final Long BUSINESS_ID = 3L;
  private static final long ORDER = 100_010L;

  @Mock private AdPackageRepository packages;
  @Mock private SubscriptionRepository subscriptions;
  @Mock private SubscriptionRenewalWindowRepository windows;
  @Mock private PaymentRepository payments;
  @Mock private PaymentIssueRepository issues;
  @Mock private AdvertisementRepository advertisements;
  @Mock private BusinessProfileRepository profiles;
  @Mock private BusinessListingRepository listings;
  @Mock private PlaceImageRepository images;
  @Mock private PayOsGateway gateway;
  @Mock private AdPaymentSyncService sync;
  @Mock private NotificationService notifications;
  @Mock private PlatformTransactionManager transactionManager;
  @Mock private SystemSettingsService settings;

  private PartnerAdService service;
  private BusinessProfile business;

  @BeforeEach
  void setUp() {
    PayOsProperties properties =
        new PayOsProperties(
            "client",
            "key",
            "checksum",
            "https://api-merchant.payos.vn",
            "http://localhost:5173/",
            Duration.ofMinutes(15),
            false);
    service =
        new PartnerAdService(
            packages,
            subscriptions,
            windows,
            payments,
            issues,
            advertisements,
            profiles,
            listings,
            images,
            gateway,
            sync,
            properties,
            notifications,
            transactionManager,
            settings,
            Clock.fixed(NOW, ZoneOffset.UTC));
    User partner = new User();
    partner.setUserId(PARTNER_ID);
    business = new BusinessProfile();
    business.setBusinessId(BUSINESS_ID);
    business.setUser(partner);
    business.setStatus("ACTIVE");
    lenient().when(profiles.findByUserUserId(PARTNER_ID)).thenReturn(Optional.of(business));
  }

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  private static AdPackage adPackage(long id, String name) {
    AdPackage item = new AdPackage();
    item.setPackageId(id);
    item.setName(name);
    item.setPrice(new BigDecimal("100000"));
    item.setDurationDays(30);
    item.setMaxPlaces(3);
    item.setStatus("ACTIVE");
    return item;
  }

  private Subscription activeSubscription(Instant end) {
    Subscription subscription = new Subscription();
    subscription.setSubscriptionId(20L);
    subscription.setBusiness(business);
    subscription.setPackageName("Gói cơ bản");
    subscription.setMaxPlaces(3);
    subscription.setDurationDays(30);
    subscription.setMonthlyFee(new BigDecimal("100000"));
    subscription.setStatus("ACTIVE");
    subscription.setStartDate(NOW.minus(Duration.ofDays(25)));
    subscription.setEndDate(end);
    return subscription;
  }

  private Payment payment(String status, User owner) {
    BusinessProfile ownerBusiness = new BusinessProfile();
    ownerBusiness.setBusinessId(BUSINESS_ID);
    ownerBusiness.setUser(owner);
    Subscription subscription = new Subscription();
    subscription.setBusiness(ownerBusiness);
    subscription.setPackageName("Gói cơ bản");
    Payment payment = new Payment();
    payment.setPaymentId(60L);
    payment.setSubscription(subscription);
    payment.setTransactionReference(String.valueOf(ORDER));
    payment.setAmount(new BigDecimal("100000"));
    payment.setStatus(status);
    lenient()
        .when(payments.findByPaymentGatewayAndTransactionReference("PAYOS", String.valueOf(ORDER)))
        .thenReturn(Optional.of(payment));
    return payment;
  }

  private User partner() {
    return business.getUser();
  }

  private BusinessListing listing(long id, String listingStatus, String placeStatus) {
    Place place = new Place();
    place.setPlaceId(100 + id);
    place.setStatus(placeStatus);
    BusinessListing listing = new BusinessListing();
    listing.setListingId(id);
    listing.setStatus(listingStatus);
    listing.setPlace(place);
    listing.setBusiness(business);
    return listing;
  }

  @Nested
  @DisplayName("activePackages")
  class ActivePackages {
    @Test
    @DisplayName("UTC076 Two ACTIVE packages → both returned in the repository's sort order")
    void returnsActivePackages() {
      when(packages.findByStatusOrderBySortOrderAscPackageIdAsc("ACTIVE"))
          .thenReturn(List.of(adPackage(1, "Gói cơ bản"), adPackage(2, "Gói nâng cao")));

      List<AdDtos.PackageItem> result = service.activePackages();

      assertThat(result).extracting(AdDtos.PackageItem::name).containsExactly("Gói cơ bản", "Gói nâng cao");
      assertThat(result.get(0).maxPlaces()).isEqualTo(3);
    }

    @Test
    @DisplayName("UTC077 No active package → empty list")
    void noActivePackages() {
      when(packages.findByStatusOrderBySortOrderAscPackageIdAsc("ACTIVE")).thenReturn(List.of());

      assertThat(service.activePackages()).isEmpty();
    }
  }

  @Nested
  @DisplayName("state")
  class State {
    @Test
    @DisplayName("UTC078 Partner with no subscription and no pending order → empty state, not renewable")
    void emptyState() {
      AdDtos.PartnerState state = service.state(PARTNER_ID);

      assertThat(state.subscription()).isNull();
      assertThat(state.pendingPayment()).isNull();
      assertThat(state.renewable()).isFalse();
      assertThat(state.eligiblePlaces()).isZero();
    }

    @Test
    @DisplayName("UTC079 ACTIVE subscription ending in 5 days with 2 ads → daysLeft 5, usedSlots 2")
    void activeSubscriptionDaysAndSlots() {
      Subscription subscription = activeSubscription(NOW.plus(Duration.ofDays(5)));
      when(subscriptions.findFirstByBusinessBusinessIdAndStatus(BUSINESS_ID, "ACTIVE"))
          .thenReturn(Optional.of(subscription));
      when(advertisements.findBySubscriptionSubscriptionIdAndStatusIn(eq(20L), any()))
          .thenReturn(List.of(new Advertisement(), new Advertisement()));

      AdDtos.PartnerState state = service.state(PARTNER_ID);

      assertThat(state.subscription().daysLeft()).isEqualTo(5);
      assertThat(state.subscription().usedSlots()).isEqualTo(2);
      assertThat(state.subscription().maxPlaces()).isEqualTo(3);
    }

    @Test
    @DisplayName("UTC080 Pending order whose payment link already expired → not shown as pending")
    void expiredLinkIsNotPending() {
      Payment pending = payment("PENDING", partner());
      pending.setCheckoutUrl("https://pay.payos.vn/web/abc");
      pending.setLinkExpiresAt(NOW.minusSeconds(1));
      when(payments.findBySubscriptionBusinessBusinessIdAndStatusOrderByPaymentIdDesc(
              BUSINESS_ID, "PENDING"))
          .thenReturn(List.of(pending));

      assertThat(service.state(PARTNER_ID).pendingPayment()).isNull();
    }

    @Test
    @DisplayName("UTC081 Pending order with a live link → returned with its checkout url; only approved listings on ACTIVE places count as eligible")
    void pendingWithLiveLinkAndEligibleCount() {
      Payment pending = payment("PENDING", partner());
      pending.setCheckoutUrl("https://pay.payos.vn/web/abc");
      pending.setLinkExpiresAt(NOW.plusSeconds(600));
      when(payments.findBySubscriptionBusinessBusinessIdAndStatusOrderByPaymentIdDesc(
              BUSINESS_ID, "PENDING"))
          .thenReturn(List.of(pending));
      when(listings.findByBusinessUserUserIdOrderByListingIdDesc(PARTNER_ID))
          .thenReturn(
              List.of(
                  listing(1, "APPROVED", "ACTIVE"),
                  listing(2, "PENDING", "ACTIVE"),
                  listing(3, "APPROVED", "INACTIVE"),
                  listing(4, "APPROVED", "ACTIVE")));

      AdDtos.PartnerState state = service.state(PARTNER_ID);

      assertThat(state.pendingPayment().checkoutUrl()).isEqualTo("https://pay.payos.vn/web/abc");
      assertThat(state.eligiblePlaces()).isEqualTo(2);
    }
  }

  @Nested
  @DisplayName("payments")
  class Payments {
    @Test
    @DisplayName("UTC082 Partner has 2 orders → page of 2 items for the partner's business only")
    void returnsOwnPayments() {
      Pageable pageable = PageRequest.of(0, 10);
      Payment first = payment("PAID", partner());
      Payment second = payment("PENDING", partner());
      second.setPaymentId(61L);
      when(payments.findBySubscriptionBusinessBusinessIdOrderByPaymentIdDesc(BUSINESS_ID, pageable))
          .thenReturn(new PageImpl<>(List.of(second, first), pageable, 2));

      PageResponse<AdDtos.PaymentItem> page = service.payments(PARTNER_ID, pageable);

      assertThat(page.total()).isEqualTo(2);
      assertThat(page.items()).extracting(AdDtos.PaymentItem::id).containsExactly(61L, 60L);
    }

    @Test
    @DisplayName("UTC083 User without a partner profile → 404")
    void noBusinessProfile() {
      ApiException ex = error(() -> service.payments(OTHER_ID, PageRequest.of(0, 10)));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("paymentStatus")
  class PaymentStatus {
    @Test
    @DisplayName("UTC084 Order PENDING → PayOS is asked again before the status is returned")
    void pendingIsReconciled() {
      payment("PENDING", partner());

      AdDtos.PaymentItem item = service.paymentStatus(PARTNER_ID, ORDER);

      verify(sync).reconcile(ORDER);
      assertThat(item.orderCode()).isEqualTo(String.valueOf(ORDER));
    }

    @Test
    @DisplayName("UTC085 Order already PAID → status returned without calling PayOS")
    void paidIsNotReconciled() {
      payment("PAID", partner());

      AdDtos.PaymentItem item = service.paymentStatus(PARTNER_ID, ORDER);

      verify(sync, never()).reconcile(ORDER);
      assertThat(item.status()).isEqualTo("PAID");
    }

    @Test
    @DisplayName("UTC086 PayOS temporarily down (ApiException) → current status still returned")
    void payOsDownIsSwallowed() {
      payment("PENDING", partner());
      doThrow(new ApiException(HttpStatus.BAD_GATEWAY, "PayOS lỗi")).when(sync).reconcile(ORDER);

      AdDtos.PaymentItem item = service.paymentStatus(PARTNER_ID, ORDER);

      assertThat(item.status()).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("UTC087 Order belongs to another partner → 404")
    void otherPartnersOrder() {
      User other = new User();
      other.setUserId(OTHER_ID);
      payment("PENDING", other);

      ApiException ex = error(() -> service.paymentStatus(PARTNER_ID, ORDER));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }
}
