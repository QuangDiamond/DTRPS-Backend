package com.dtrps.modules.payment.controller;

import com.dtrps.common.PageResponse;
import com.dtrps.exception.ApiException;
import com.dtrps.modules.payment.dto.AdDtos;
import com.dtrps.modules.payment.service.PartnerAdService;
import com.dtrps.modules.payment.service.PaymentIssueService;
import com.dtrps.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Controller cho Doi tac: mua goi quang cao, thanh toan PayOS, kiem tra/huy don va chon dia diem. */
@RestController
@Validated
@RequestMapping("/api/partner")
@PreAuthorize("hasRole('BUSINESS_OWNER')") // Security chi cho phep tai khoan co role BUSINESS_OWNER
public class PartnerAdController {
  private final PartnerAdService adService;
  private final PaymentIssueService issueService;

  public PartnerAdController(PartnerAdService adService, PaymentIssueService issueService) {
    this.adService = adService;
    this.issueService = issueService;
  }

  // Buoc 1: Lay danh sach cac goi quang cao dang mo ban (status = ACTIVE)
  @GetMapping("/ad-packages")
  public List<AdDtos.PackageItem> packages() {
    return adService.activePackages();
  }

  // Lay trang thai goi hien tai, don cho thanh toan (neu co), quyen gia han va so dia diem hop le
  @GetMapping("/ad-subscription")
  public AdDtos.PartnerState state(@AuthenticationPrincipal Jwt jwt) {
    return adService.state(CurrentUser.id(jwt));
  }

  // Luong mua goi moi: nhan packageId + header Origin -> goi PartnerAdService.checkout tao don va link QR PayOS
  @PostMapping("/ad-subscription/checkout")
  @ResponseStatus(HttpStatus.CREATED)
  public AdDtos.CheckoutResponse checkout(
      @AuthenticationPrincipal Jwt jwt,
      @Valid @RequestBody AdDtos.CheckoutRequest request,
      @org.springframework.web.bind.annotation.RequestHeader(value = "Origin", required = false)
          String origin) {
    return adService.checkout(CurrentUser.id(jwt), request.packageId(), origin);
  }

  // Luong gia han goi dang chay (chi hop le khi da mo cua so gia han) -> tao don RENEWAL va link QR PayOS
  @PostMapping("/ad-subscription/renew")
  @ResponseStatus(HttpStatus.CREATED)
  public AdDtos.CheckoutResponse renew(
      @AuthenticationPrincipal Jwt jwt,
      @org.springframework.web.bind.annotation.RequestHeader(value = "Origin", required = false)
          String origin) {
    return adService.renew(CurrentUser.id(jwt), origin);
  }

  // Lay lich su thanh toan cua doi tac (co phan trang)
  @GetMapping("/payments")
  public PageResponse<AdDtos.PaymentItem> payments(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(defaultValue = "0") @Min(0) int page,
      @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) {
    return adService.payments(CurrentUser.id(jwt), PageRequest.of(page, size));
  }

  // Trang ket qua goi polling vao day sau khi PayOS redirect ve -> BE tu hoi lai PayOS chu khong tin URL
  @GetMapping("/payments/{orderCode}")
  public AdDtos.PaymentItem payment(
      @AuthenticationPrincipal Jwt jwt, @PathVariable long orderCode) {
    return adService.paymentStatus(CurrentUser.id(jwt), orderCode);
  }

  // Doi tac bam "Huy don": BE doi soat lai PayOS truoc, neu that su chua tra tien moi huy
  @PostMapping("/payments/{orderCode}/cancel")
  public AdDtos.PaymentItem cancel(
      @AuthenticationPrincipal Jwt jwt, @PathVariable long orderCode) {
    return adService.cancelPayment(CurrentUser.id(jwt), orderCode);
  }

  // Nut "Toi da thanh toan, kiem tra lai": chu dong hoi lai PayOS ngay lap tuc
  @PostMapping("/payments/{orderCode}/check")
  public AdDtos.PaymentItem check(
      @AuthenticationPrincipal Jwt jwt, @PathVariable long orderCode) {
    return adService.checkPayment(CurrentUser.id(jwt), orderCode);
  }

  // Doi tac gui phieu bao su co thanh toan (kem anh bien lai + ma giao dich ngan hang) cho Admin
  @PostMapping("/payments/{orderCode}/issues")
  @ResponseStatus(HttpStatus.CREATED)
  public void reportIssue(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable long orderCode,
      @Valid @RequestBody AdDtos.ReportIssueRequest request) {
    issueService.report(CurrentUser.id(jwt), orderCode, request);
  }

  // Lay danh sach dia diem cua doi tac de chon quang cao trong goi dang chay
  @GetMapping("/ad-slots")
  public AdDtos.SlotsResponse slots(@AuthenticationPrincipal Jwt jwt) {
    return adService.slots(CurrentUser.id(jwt));
  }

  // Luu danh sach dia diem duoc chon quang cao (+ anh banner rieng neu co)
  @PutMapping("/ad-slots")
  public AdDtos.SlotsResponse saveSlots(
      @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AdDtos.SaveSlotsRequest request) {
    if (request.items() != null) {
      return adService.saveSlotItems(CurrentUser.id(jwt), request.items());
    }
    if (request.listingIds() != null) {
      return adService.saveSlots(CurrentUser.id(jwt), request.listingIds());
    }
    throw new ApiException(HttpStatus.BAD_REQUEST, "Vui lòng chọn địa điểm");
  }
}
