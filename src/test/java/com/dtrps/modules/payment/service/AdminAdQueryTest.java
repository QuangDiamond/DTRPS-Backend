package com.dtrps.modules.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.common.PageResponse;
import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.advertisement.repository.AdvertisementRepository;
import com.dtrps.modules.businessowner.entity.BusinessProfile;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.payment.dto.AdDtos;
import com.dtrps.modules.payment.entity.AdPackage;
import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.entity.Subscription;
import com.dtrps.modules.payment.repository.AdPackageRepository;
import com.dtrps.modules.payment.repository.PaymentIssueRepository;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.payment.repository.SubscriptionRepository;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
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
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;

/**
 * Unit test AdminAdService.packages / changePackageStatus / paymentStats / orderCodeOf / payment /
 * payments / subscriptions / advertisements — sheet Payment, UTC088–UTC099 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class AdminAdQueryTest {
  private static final Instant NOW = Instant.parse("2026-11-19T03:00:00Z");
  private static final Long ADMIN_ID = 1L;
  private static final Pageable PAGE = PageRequest.of(0, 10);

  @Mock private AdPackageRepository packages;
  @Mock private PaymentRepository payments;
  @Mock private PaymentIssueRepository issues;
  @Mock private SubscriptionRepository subscriptions;
  @Mock private AdvertisementRepository advertisements;
  @Mock private PlaceImageRepository images;
  @Mock private UserRepository users;
  @Mock private AdSubscriptionOps subscriptionOps;
  @Mock private AuditService auditService;
  @Mock private NotificationService notifications;

  private AdminAdService service;

  @BeforeEach
  void setUp() {
    service =
        new AdminAdService(
            packages,
            payments,
            issues,
            subscriptions,
            advertisements,
            images,
            users,
            subscriptionOps,
            auditService,
            notifications,
            Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static ApiException error(Runnable action) {
    return catchThrowableOfType(action::run, ApiException.class);
  }

  private static AdPackage adPackage(long id, String name, int order) {
    AdPackage item = new AdPackage();
    item.setPackageId(id);
    item.setName(name);
    item.setPrice(new BigDecimal("100000"));
    item.setDurationDays(30);
    item.setMaxPlaces(3);
    item.setSortOrder(order);
    item.setStatus("ACTIVE");
    return item;
  }

  private static Payment payment(long id, String orderCode) {
    BusinessProfile business = new BusinessProfile();
    business.setBusinessId(3L);
    business.setBusinessName("Cty Du lịch A");
    Subscription subscription = new Subscription();
    subscription.setBusiness(business);
    subscription.setPackageName("Gói cơ bản");
    Payment payment = new Payment();
    payment.setPaymentId(id);
    payment.setSubscription(subscription);
    payment.setTransactionReference(orderCode);
    payment.setAmount(new BigDecimal("100000"));
    payment.setStatus("SUCCESS");
    return payment;
  }

  @Nested
  @DisplayName("packages / changePackageStatus")
  class Packages {
    @Test
    @DisplayName("UTC088 Two packages including a disabled one → all returned in sort order")
    void listsAllPackages() {
      AdPackage disabled = adPackage(2, "Gói cũ", 2);
      disabled.setStatus("INACTIVE");
      when(packages.findAllByOrderBySortOrderAscPackageIdAsc())
          .thenReturn(List.of(adPackage(1, "Gói cơ bản", 1), disabled));

      List<AdDtos.PackageItem> result = service.packages();

      assertThat(result).extracting(AdDtos.PackageItem::id).containsExactly(1L, 2L);
      assertThat(result.get(1).status()).isEqualTo("INACTIVE");
    }

    @Test
    @DisplayName("UTC089 No package yet → empty list")
    void noPackages() {
      when(packages.findAllByOrderBySortOrderAscPackageIdAsc()).thenReturn(List.of());

      assertThat(service.packages()).isEmpty();
    }

    @Test
    @DisplayName("UTC090 Admin disables a package → status INACTIVE and the change is audited")
    void changeStatus() {
      AdPackage item = adPackage(1, "Gói cơ bản", 1);
      when(packages.findById(1L)).thenReturn(Optional.of(item));

      AdDtos.PackageItem result = service.changePackageStatus(ADMIN_ID, 1L, "INACTIVE");

      assertThat(result.status()).isEqualTo("INACTIVE");
      verify(auditService).record(ADMIN_ID, "AD_PACKAGE_STATUS", "ad_packages", 1L, "INACTIVE");
    }

    @Test
    @DisplayName("UTC091 Package id does not exist → 404")
    void changeStatusNotFound() {
      ApiException ex = error(() -> service.changePackageStatus(ADMIN_ID, 404L, "INACTIVE"));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("paymentStats")
  class Stats {
    @Test
    @DisplayName("UTC092 Dashboard counters → revenue since the 1st of the month and each status count passed through")
    void collectsCounters() {
      when(payments.revenueSince(any(Instant.class))).thenReturn(new BigDecimal("500000"));
      when(payments.countByStatus("SUCCESS")).thenReturn(5L);
      when(payments.countByStatus("PENDING")).thenReturn(2L);
      when(payments.countByNeedsReviewTrue()).thenReturn(1L);
      when(issues.countByStatus("OPEN")).thenReturn(3L);
      when(advertisements.countByStatus("PENDING")).thenReturn(4L);

      AdDtos.PaymentStats stats = service.paymentStats();

      assertThat(stats.revenueThisMonth()).isEqualByComparingTo("500000");
      assertThat(stats.success()).isEqualTo(5);
      assertThat(stats.pending()).isEqualTo(2);
      assertThat(stats.needsReview()).isEqualTo(1);
      assertThat(stats.openIssues()).isEqualTo(3);
      assertThat(stats.pendingAds()).isEqualTo(4);
    }
  }

  @Nested
  @DisplayName("orderCodeOf / payment")
  class PaymentLookup {
    @Test
    @DisplayName("UTC093 Payment 50 with reference \"100010\" → order code 100010")
    void orderCode() {
      when(payments.findWithDetailsByPaymentId(50L)).thenReturn(Optional.of(payment(50, "100010")));

      assertThat(service.orderCodeOf(50L)).isEqualTo(100_010L);
    }

    @Test
    @DisplayName("UTC094 Payment id does not exist → 404")
    void orderCodeNotFound() {
      ApiException ex = error(() -> service.orderCodeOf(404L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("UTC095 Existing payment → detail shows business name, package name and amount")
    void paymentDetail() {
      when(payments.findWithDetailsByPaymentId(50L)).thenReturn(Optional.of(payment(50, "100010")));

      AdDtos.AdminPayment result = service.payment(50L);

      assertThat(result.orderCode()).isEqualTo("100010");
      assertThat(result.businessName()).isEqualTo("Cty Du lịch A");
      assertThat(result.packageName()).isEqualTo("Gói cơ bản");
      assertThat(result.amount()).isEqualByComparingTo("100000");
    }

    @Test
    @DisplayName("UTC096 Payment id does not exist → 404")
    void paymentNotFound() {
      ApiException ex = error(() -> service.payment(404L));

      assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Nested
  @DisplayName("payments / subscriptions / advertisements lists")
  class Lists {
    @Test
    @DisplayName("UTC097 Payments search with keyword and status filters, one match → page of 1 item")
    void paymentsPage() {
      when(payments.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(payment(50, "100010")), PAGE, 1));

      PageResponse<AdDtos.AdminPayment> result =
          service.payments("cty", "SUCCESS", null, false, null, null, PAGE);

      assertThat(result.total()).isEqualTo(1);
      assertThat(result.items().get(0).orderCode()).isEqualTo("100010");
    }

    @Test
    @DisplayName("UTC098 Subscriptions search with no match → empty page, no error")
    void subscriptionsEmpty() {
      when(subscriptions.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(), PAGE, 0));

      PageResponse<AdDtos.AdminSubscription> result = service.subscriptions("zzz", null, PAGE);

      assertThat(result.total()).isZero();
      assertThat(result.items()).isEmpty();
    }

    @Test
    @DisplayName("UTC099 Advertisements filtered by status PENDING, no match → empty page")
    void advertisementsEmpty() {
      when(advertisements.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(), PAGE, 0));

      PageResponse<AdDtos.AdminAdvertisement> result = service.advertisements(null, "PENDING", PAGE);

      assertThat(result.total()).isZero();
    }
  }
}
