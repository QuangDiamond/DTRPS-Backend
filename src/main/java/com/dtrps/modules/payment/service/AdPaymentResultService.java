package com.dtrps.modules.payment.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.notification.dto.Notice;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.entity.PaymentIssue;
import com.dtrps.modules.payment.entity.Subscription;
import com.dtrps.modules.payment.repository.PaymentIssueRepository;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.payment.repository.SubscriptionRenewalWindowRepository;
import com.dtrps.modules.payment.repository.SubscriptionRepository;
import com.dtrps.modules.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Áp dụng kết quả thanh toán. Webhook, trang kết quả, nút đối soát và job nền đều đi qua đây; dòng
 * giao dịch bị khoá nên chạy lại nhiều lần vẫn chỉ kích hoạt một lần.
 */
@Service
public class AdPaymentResultService {
  private static final Logger log = LoggerFactory.getLogger(AdPaymentResultService.class);

  static final String GATEWAY = "PAYOS";
  static final String PENDING = "PENDING";
  static final String SUCCESS = "SUCCESS";
  static final String CANCELLED = "CANCELLED";
  static final String FAILED = "FAILED";
  static final String ACTIVE = "ACTIVE";
  static final String INITIAL = "INITIAL";
  static final String RENEWAL = "RENEWAL";
  static final String AUDIT_ENTITY = "payments";

  /** Kết quả từ PayOS; {@code amount}: số tiền thực nhận (chỉ có nghĩa khi PAID) */
  public record GatewayResult(String status, long amount, String reference) {}

  private final PaymentRepository payments;
  private final SubscriptionRepository subscriptions;
  private final SubscriptionRenewalWindowRepository windows;
  private final PaymentIssueRepository issues;
  private final UserRepository users;
  private final AdSubscriptionOps subscriptionOps;
  private final AuditService auditService;
  private final NotificationService notifications;
  private final Clock clock;

  public AdPaymentResultService(
      PaymentRepository payments,
      SubscriptionRepository subscriptions,
      SubscriptionRenewalWindowRepository windows,
      PaymentIssueRepository issues,
      UserRepository users,
      AdSubscriptionOps subscriptionOps,
      AuditService auditService,
      NotificationService notifications,
      Clock clock) {
    this.payments = payments;
    this.subscriptions = subscriptions;
    this.windows = windows;
    this.issues = issues;
    this.users = users;
    this.subscriptionOps = subscriptionOps;
    this.auditService = auditService;
    this.notifications = notifications;
    this.clock = clock;
  }

  // Diem tap trung duy nhat ghi ket qua thanh toan (Webhook, Polling, Check, Job nen deu di qua day)
  @Transactional
  public void apply(long orderCode, GatewayResult result) {
    // Buoc 1: Khoa dong payment trong DB bang PESSIMISTIC_WRITE (SELECT ... FOR UPDATE) de chong xu ly trung 2 luong
    Optional<Payment> found = payments.lockByReference(GATEWAY, String.valueOf(orderCode));
    if (found.isEmpty()) {
      // Bo qua don khong ton tai (vi du don test khi dang ky webhook tren dashboard PayOS)
      log.info("PayOS result for unknown order {}", orderCode);
      return;
    }
    Payment payment = found.get();
    // Buoc 2: Cap nhat trang thai goc tu PayOS va ma tham chieu ngan hang (neu co)
    payment.setGatewayStatus(result.status());
    if (result.reference() != null && !result.reference().isBlank()) {
      payment.setBankReference(result.reference());
    }
    // Buoc 3: Re nhanh xu ly theo trang thai PayOS tra ve
    switch (result.status()) {
      case "PAID" -> onPaid(payment, result.amount());
      case "CANCELLED", "EXPIRED" -> onCancelled(payment, result.status());
      case "PENDING", "PROCESSING" -> {
        // Van dang cho khach chuyen khoan, giu nguyen trang thai
      }
      default -> {
        if (PENDING.equals(payment.getStatus())) {
          flagForReview(payment, "PayOS trả trạng thái lạ: " + result.status());
        }
      }
    }
  }

  // Xu ly khi PayOS bao PAID: kiem tra idempotency (da SUCCESS thi bo qua) va doi chieu dung so tien
  private void onPaid(Payment payment, long amountPaid) {
    if (SUCCESS.equals(payment.getStatus()) || "REFUNDED".equals(payment.getStatus())) {
      return;
    }
    // Neu so tien thuc nhan khac gia goi -> bat co needs_review = true cho Admin kiem tra, khong tu kich hoat
    if (payment.getAmount().compareTo(BigDecimal.valueOf(amountPaid)) != 0) {
      flagForReview(
          payment, "Sai số tiền: cần " + payment.getAmount() + ", PayOS báo " + amountPaid);
      return;
    }
    complete(payment);
  }

  // Admin kich hoat tay tu phieu su co khi da doi chieu thay tien trong sao ke ngan hang
  @Transactional
  public void activateFromIssue(Long adminId, Long issueId, String bankReference, String reason) {
    // Khoa phieu su co + khoa dong payment de dam bao an toan dong thoi
    PaymentIssue issue =
        issues
            .lockById(issueId)
            .orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy phiếu sự cố"));
    if (!"OPEN".equals(issue.getStatus())) {
      throw new ApiException(HttpStatus.CONFLICT, "Phiếu này đã được xử lý");
    }
    Payment payment =
        payments
            .lockByReference(GATEWAY, issue.getPayment().getTransactionReference())
            .orElseThrow();
    if (SUCCESS.equals(payment.getStatus()) || "REFUNDED".equals(payment.getStatus())) {
      throw new ApiException(HttpStatus.CONFLICT, "Đơn này đã được ghi nhận thanh toán");
    }
    payment.setBankReference(bankReference);
    payment.setGatewayStatus("MANUAL");
    if (!complete(payment)) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "Không kích hoạt được: đối tác đang có gói khác hoặc gói cần gia hạn đã kết thúc");
    }
    // Go co review, luu ghi chu + nguoi xu ly phieu va ghi nhat ky audit_logs
    payment.setNeedsReview(false);
    issue.setResolutionNote(reason);
    issue.setHandledBy(users.getReferenceById(adminId));
    auditService.record(
        adminId,
        "AD_PAYMENT_MANUAL_ACTIVATED",
        AUDIT_ENTITY,
        payment.getPaymentId(),
        bankReference + ": " + reason);
  }

  // Hoan tat thanh toan: cap nhat payments = SUCCESS, kich hoat/gia han subscription, dong phieu su co, ghi audit va day SSE
  private boolean complete(Payment payment) {
    Instant now = clock.instant();
    payment.setStatus(SUCCESS);
    payment.setPaidAt(now);

    // Khoa dong subscription de cap nhat trang thai ACTIVE hoac cong them ngay gia han
    Subscription subscription =
        subscriptions.lockById(payment.getSubscription().getSubscriptionId()).orElseThrow();
    boolean activated =
        RENEWAL.equals(payment.getPaymentType())
            ? renew(payment, subscription)
            : activate(payment, subscription, now);

    Long userId = payment.getUser().getUserId();
    // Ghi nhat ky vao bang audit_logs
    auditService.record(
        userId, "AD_PAYMENT_SUCCESS", AUDIT_ENTITY, payment.getPaymentId(), payment.getAmount().toPlainString());
    if (!activated) {
      return false;
    }
    // Neu don nay co phieu su co dang OPEN -> tu dong dong sang RESOLVED
    issues
        .findFirstByPaymentPaymentIdAndStatus(payment.getPaymentId(), "OPEN")
        .ifPresent(
            issue -> {
              issue.setStatus("RESOLVED");
              issue.setResolutionNote("PayOS đã xác nhận thanh toán");
              issue.setHandledAt(now);
            });
    // Day thong bao realtime (SSE) + luu DB cho Doi tac va tat ca Admin sau khi commit
    Notice notice =
        new Notice(
            "AD_PAYMENT_SUCCESS",
            "Thanh toán thành công",
            RENEWAL.equals(payment.getPaymentType())
                ? "\"" + subscription.getPackageName() + "\" đã được gia hạn."
                : "\"" + subscription.getPackageName() + "\" đã kích hoạt. Hãy chọn địa điểm quảng cáo.",
            "/partner/ads",
            data(payment));
    notifications.notifyUser(userId, notice);
    notifications.notifyAdmins(
        new Notice(
            "AD_PAYMENT_SUCCESS",
            "Đối tác vừa mua gói quảng cáo",
            subscription.getBusiness().getBusinessName()
                + " đã thanh toán \""
                + subscription.getPackageName()
                + "\".",
            "/admin/payments",
            data(payment)),
        null);
    return true;
  }

  // Kich hoat goi mua moi: start_date = now, end_date = now + duration_days; neu da co goi ACTIVE khac thi gan co review
  private boolean activate(Payment payment, Subscription subscription, Instant now) {
    if (ACTIVE.equals(subscription.getStatus())) {
      return false;
    }
    boolean hasOther =
        subscriptions.existsByBusinessBusinessIdAndStatus(
            subscription.getBusiness().getBusinessId(), ACTIVE);
    if (hasOther) {
      subscription.setStatus(CANCELLED);
      flagForReview(payment, "Trả tiền khi đối tác đã có gói khác đang chạy, cần hoàn tiền");
      return false;
    }
    subscription.setStatus(ACTIVE);
    subscription.setCancelReason(null);
    subscription.setStartDate(now);
    subscription.setEndDate(now.plus(Duration.ofDays(subscription.getDurationDays())));
    return true;
  }

  // Gia han goi: cong them duration_days vao end_date cu, keo dai cac quang cao dang chay va dong cua so gia han (USED)
  private boolean renew(Payment payment, Subscription subscription) {
    if (!ACTIVE.equals(subscription.getStatus())) {
      flagForReview(payment, "Trả tiền gia hạn khi gói đã kết thúc, cần hoàn tiền");
      return false;
    }
    subscription.setEndDate(
        subscription.getEndDate().plus(Duration.ofDays(subscription.getDurationDays())));
    subscriptionOps.extendAds(subscription);
    windows
        .findFirstBySubscriptionSubscriptionIdAndStatus(subscription.getSubscriptionId(), "OPEN")
        .ifPresent(window -> window.setStatus("USED"));
    return true;
  }

  // Xu ly don bi huy hoac het han: doi payment = CANCELLED, doi subscription = CANCELLED (neu la don mua moi) va bao SSE
  private void onCancelled(Payment payment, String gatewayStatus) {
    if (!PENDING.equals(payment.getStatus())) {
      return;
    }
    payment.setStatus(CANCELLED);
    Subscription subscription = payment.getSubscription();
    if (INITIAL.equals(payment.getPaymentType()) && PENDING.equals(subscription.getStatus())) {
      subscription.setStatus(CANCELLED);
      subscription.setCancelReason("Đơn thanh toán đã huỷ hoặc hết hạn");
    }
    notifications.notifyUser(
        payment.getUser().getUserId(),
        new Notice(
            "AD_PAYMENT_CANCELLED",
            "Đơn thanh toán đã kết thúc",
            "EXPIRED".equals(gatewayStatus)
                ? "Đơn thanh toán đã hết hạn. Bạn có thể mua lại gói bất cứ lúc nào."
                : "Đơn thanh toán đã được huỷ.",
            "/partner/ads",
            data(payment)));
  }

  // Bat co needs_review = true cho don bat thuong (sai tien, tra tien khi da co goi) va thong bao Admin
  private void flagForReview(Payment payment, String note) {
    boolean first = !payment.isNeedsReview();
    payment.setNeedsReview(true);
    payment.setReviewNote(note);
    if (first) {
      notifications.notifyAdmins(
          new Notice(
              "AD_PAYMENT_REVIEW",
              "Giao dịch cần kiểm tra",
              "Đơn " + payment.getTransactionReference() + ": " + note,
              "/admin/payments?review=true",
              data(payment)),
          null);
    }
  }

  private static Map<String, Object> data(Payment payment) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("paymentId", payment.getPaymentId());
    data.put("orderCode", payment.getTransactionReference());
    data.put("status", payment.getStatus());
    return data;
  }
}
