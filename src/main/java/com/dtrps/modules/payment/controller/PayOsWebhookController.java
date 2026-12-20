package com.dtrps.modules.payment.controller;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.SystemSettingsService;
import com.dtrps.modules.payment.service.AdPaymentResultService;
import com.dtrps.modules.payment.service.PayOsGateway;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Webhook cong khai nhan ket qua thanh toan tu PayOS (khong dung JWT ma xac thuc bang chu ky HMAC-SHA256). */
@RestController
public class PayOsWebhookController {
  private static final String PAID_CODE = "00";

  private final PayOsGateway gateway;
  private final AdPaymentResultService results;

  private final SystemSettingsService settings;

  public PayOsWebhookController(
      PayOsGateway gateway, AdPaymentResultService results, SystemSettingsService settings) {
    this.gateway = gateway;
    this.results = results;
    this.settings = settings;
  }

  @PostMapping("/api/payments/payos/webhook")
  public Map<String, Boolean> receive(@RequestBody JsonNode body) {
    // Buoc 1: Tach object "data" va kiem tra chu ky HMAC-SHA256 voi checksumKey truoc moi xu ly
    JsonNode data = body.path("data");
    if (!gateway.verifyWebhook(data, body.path("signature").asText(null))) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Chữ ký không hợp lệ");
    }
    // Buoc 2: Luu moc thoi gian lan cuoi PayOS goi webhook (hien thi trong Cai dat he thong cua Admin)
    settings.markPayOsWebhook();
    // Buoc 3: Neu ma code == "00" (da thanh toan thanh cong) -> chuyen sang AdPaymentResultService.apply de kich hoat goi
    if (PAID_CODE.equals(data.path("code").asText())) {
      results.apply(
          data.path("orderCode").asLong(),
          new AdPaymentResultService.GatewayResult(
              "PAID", data.path("amount").asLong(), data.path("reference").asText(null)));
    }
    // Buoc 4: Tra ve { "success": true } de PayOS biet server da nhan webhook thanh cong
    return Map.of("success", true);
  }
}
