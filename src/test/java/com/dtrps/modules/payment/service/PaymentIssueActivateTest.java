package com.dtrps.modules.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.businessowner.entity.BusinessProfile;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.payment.dto.AdDtos;
import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.entity.PaymentIssue;
import com.dtrps.modules.payment.entity.Subscription;
import com.dtrps.modules.payment.repository.PaymentIssueRepository;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;

/** Unit test PaymentIssueService.activate — sheet Payment, UTC100–UTC102 trong Report5.1. */
@ExtendWith(MockitoExtension.class)
class PaymentIssueActivateTest {
  private static final Long ADMIN_ID = 1L;
  private static final Long ISSUE_ID = 9L;

  @Mock private PaymentIssueRepository issues;
  @Mock private PaymentRepository payments;
  @Mock private UserRepository users;
  @Mock private AdPaymentSyncService sync;
  @Mock private AdPaymentResultService results;
  @Mock private AuditService auditService;
  @Mock private NotificationService notifications;
  @Mock private PlatformTransactionManager transactionManager;

  private PaymentIssueService service;

  @BeforeEach
  void setUp() {
    service =
        new PaymentIssueService(
            issues,
            payments,
            users,
            sync,
            results,
            auditService,
            notifications,
            transactionManager,
            Clock.fixed(Instant.parse("2026-11-19T03:00:00Z"), ZoneOffset.UTC));
  }

  private PaymentIssue issue() {
    BusinessProfile business = new BusinessProfile();
    business.setBusinessId(3L);
    business.setBusinessName("Cty Du lịch A");
    Subscription subscription = new Subscription();
    subscription.setBusiness(business);
    subscription.setPackageName("Gói cơ bản");
    Payment payment = new Payment();
    payment.setPaymentId(60L);
    payment.setSubscription(subscription);
    payment.setTransactionReference("100010");
    payment.setAmount(new BigDecimal("100000"));
    payment.setStatus("SUCCESS");
    PaymentIssue issue = new PaymentIssue();
    issue.setIssueId(ISSUE_ID);
    issue.setPayment(payment);
    issue.setStatus("RESOLVED");
    return issue;
  }

  @Test
  @DisplayName("UTC100 Bank reference and reason with surrounding spaces → trimmed before activation, resolved issue returned")
  void activatesWithTrimmedInput() {
    when(issues.findWithDetailsByIssueId(ISSUE_ID)).thenReturn(Optional.of(issue()));

    AdDtos.AdminPaymentIssue result =
        service.activate(ADMIN_ID, ISSUE_ID, "  FT2611190001 ", "  Đã thấy tiền trong sao kê ");

    verify(results).activateFromIssue(ADMIN_ID, ISSUE_ID, "FT2611190001", "Đã thấy tiền trong sao kê");
    assertThat(result.status()).isEqualTo("RESOLVED");
    assertThat(result.orderCode()).isEqualTo("100010");
  }

  @Test
  @DisplayName("UTC101 Issue already handled → activation error (409) reaches the caller, nothing returned")
  void activationRejected() {
    doThrow(new ApiException(HttpStatus.CONFLICT, "Phiếu này đã được xử lý"))
        .when(results)
        .activateFromIssue(ADMIN_ID, ISSUE_ID, "FT1", "ok");

    ApiException ex =
        catchThrowableOfType(
            () -> service.activate(ADMIN_ID, ISSUE_ID, "FT1", "ok"), ApiException.class);

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
  }

  @Test
  @DisplayName("UTC102 Issue id does not exist → 404")
  void issueNotFound() {
    ApiException ex =
        catchThrowableOfType(
            () -> service.activate(ADMIN_ID, 404L, "FT1", "ok"), ApiException.class);

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
  }
}
