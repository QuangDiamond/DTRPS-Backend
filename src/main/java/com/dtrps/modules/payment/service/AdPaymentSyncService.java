package com.dtrps.modules.payment.service;

import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.payment.service.AdPaymentResultService.GatewayResult;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Service doi soat 1 don thanh toan voi PayOS. Goi API mang nam ngoai DB transaction;
 * viec ghi ket qua vao DB do AdPaymentResultService.apply dam nhiem.
 */
@Service
public class AdPaymentSyncService {
  private static final Logger log = LoggerFactory.getLogger(AdPaymentSyncService.class);
  private static final String EXPIRED_REASON = "Hết hạn thanh toán";

  private final PaymentRepository payments;
  private final PayOsGateway gateway;
  private final AdPaymentResultService results;
  private final Clock clock;

  public AdPaymentSyncService(
      PaymentRepository payments,
      PayOsGateway gateway,
      AdPaymentResultService results,
      Clock clock) {
    this.payments = payments;
    this.gateway = gateway;
    this.results = results;
    this.clock = clock;
  }

  // Doi soat don: hoi trang thai thuc te tren PayOS roi cap nhat DB; neu link qua han van PENDING thi tu dong huy
  public void reconcile(long orderCode) {
    Payment payment = find(orderCode);
    if (payment == null) {
      return;
    }
    // Don chua tung tao duoc link QR tren PayOS -> chuyen sang CANCELLED
    if (payment.getCheckoutUrl() == null) {
      if (AdPaymentResultService.PENDING.equals(payment.getStatus())) {
        results.apply(orderCode, new GatewayResult("CANCELLED", 0, null));
      }
      return;
    }
    // Buoc 1: Goi GET /v2/payment-requests/{orderCode} tren PayOS
    PayOsGateway.OrderStatus status = gateway.getStatus(orderCode);
    // Buoc 2: Ap dung ket qua (PAID / CANCELLED / EXPIRED / PENDING) vao DB
    results.apply(orderCode, new GatewayResult(status.status(), status.amountPaid(), null));

    // Buoc 3: Neu van dang PENDING nhung link da qua han (link_expires_at) -> huy tren PayOS va dong don
    Payment current = find(orderCode);
    boolean stillWaiting =
        current != null
            && AdPaymentResultService.PENDING.equals(current.getStatus())
            && "PENDING".equals(status.status());
    if (stillWaiting
        && current.getLinkExpiresAt() != null
        && !clock.instant().isBefore(current.getLinkExpiresAt())) {
      cancelOnGateway(orderCode, EXPIRED_REASON);
      results.apply(orderCode, new GatewayResult("EXPIRED", 0, null));
    }
  }

  // Doi tac bam huy don: luon reconcile (hoi PayOS) truoc de tranh huy nham don vua thanh toan xong
  public void cancelByPartner(long orderCode) {
    reconcile(orderCode);
    Payment current = find(orderCode);
    if (current != null && AdPaymentResultService.PENDING.equals(current.getStatus())) {
      cancelOnGateway(orderCode, "Đối tác huỷ đơn");
      results.apply(orderCode, new GatewayResult("CANCELLED", 0, null));
    }
  }

  // Goi API huy link tren PayOS (neu PayOS bao loi vi link da het han thi chi log lai, khong nem loi)
  private void cancelOnGateway(long orderCode, String reason) {
    try {
      gateway.cancel(orderCode, reason);
    } catch (RuntimeException e) {
      log.info("PayOS cancel skipped for order {}", orderCode);
    }
  }

  private Payment find(long orderCode) {
    return payments
        .findByPaymentGatewayAndTransactionReference(
            AdPaymentResultService.GATEWAY, String.valueOf(orderCode))
        .orElse(null);
  }
}
