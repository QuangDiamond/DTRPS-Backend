package com.dtrps.modules.payment.service;

import com.dtrps.common.PageResponse;
import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.SystemSettingsService;
import com.dtrps.modules.advertisement.entity.Advertisement;
import com.dtrps.modules.advertisement.repository.AdvertisementRepository;
import com.dtrps.modules.businessowner.entity.BusinessListing;
import com.dtrps.modules.businessowner.entity.BusinessProfile;
import com.dtrps.modules.businessowner.repository.BusinessListingRepository;
import com.dtrps.modules.businessowner.repository.BusinessProfileRepository;
import com.dtrps.modules.notification.dto.Notice;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.payment.config.PayOsProperties;
import com.dtrps.modules.payment.dto.AdDtos;
import com.dtrps.modules.payment.entity.AdPackage;
import com.dtrps.modules.payment.entity.Payment;
import com.dtrps.modules.payment.entity.PaymentIssue;
import com.dtrps.modules.payment.entity.Subscription;
import com.dtrps.modules.payment.entity.SubscriptionRenewalWindow;
import com.dtrps.modules.payment.repository.AdPackageRepository;
import com.dtrps.modules.payment.repository.PaymentIssueRepository;
import com.dtrps.modules.payment.repository.PaymentRepository;
import com.dtrps.modules.payment.repository.SubscriptionRenewalWindowRepository;
import com.dtrps.modules.payment.repository.SubscriptionRepository;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceImage;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Đối tác mua / gia hạn gói quảng cáo và chọn địa điểm được quảng cáo. */
@Service
public class PartnerAdService {
  private static final String ACTIVE = "ACTIVE";
  private static final String PENDING = "PENDING";
  private static final String PUBLISHED = "PUBLISHED";
  private static final String REJECTED = "REJECTED";
  private static final String SUSPENDED = "SUSPENDED";
  private static final String APPROVED = "APPROVED";
  private static final String RESULT_PATH = "/partner/ads/payment-result";
  private static final String ADMIN_ADS = "/admin/payments?tab=advertisements";

  private final AdPackageRepository packages;
  private final SubscriptionRepository subscriptions;
  private final SubscriptionRenewalWindowRepository windows;
  private final PaymentRepository payments;
  private final PaymentIssueRepository issues;
  private final AdvertisementRepository advertisements;
  private final BusinessProfileRepository profiles;
  private final BusinessListingRepository listings;
  private final PlaceImageRepository images;
  private final PayOsGateway gateway;
  private final AdPaymentSyncService sync;
  private final PayOsProperties properties;
  private final NotificationService notifications;
  private final TransactionTemplate transaction;
  private final Clock clock;

  private final SystemSettingsService settings;

  public PartnerAdService(
      AdPackageRepository packages,
      SubscriptionRepository subscriptions,
      SubscriptionRenewalWindowRepository windows,
      PaymentRepository payments,
      PaymentIssueRepository issues,
      AdvertisementRepository advertisements,
      BusinessProfileRepository profiles,
      BusinessListingRepository listings,
      PlaceImageRepository images,
      PayOsGateway gateway,
      AdPaymentSyncService sync,
      PayOsProperties properties,
      NotificationService notifications,
      PlatformTransactionManager transactionManager,
      SystemSettingsService settings,
      Clock clock) {
    this.settings = settings;
    this.packages = packages;
    this.subscriptions = subscriptions;
    this.windows = windows;
    this.payments = payments;
    this.issues = issues;
    this.advertisements = advertisements;
    this.profiles = profiles;
    this.listings = listings;
    this.images = images;
    this.gateway = gateway;
    this.sync = sync;
    this.properties = properties;
    this.notifications = notifications;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  // ===== Xem =====

  @Transactional(readOnly = true)
  public List<AdDtos.PackageItem> activePackages() {
    return packages.findByStatusOrderBySortOrderAscPackageIdAsc(ACTIVE).stream()
        .map(AdMappers::toPackage)
        .toList();
  }

  @Transactional(readOnly = true)
  public AdDtos.PartnerState state(Long userId) {
    BusinessProfile business = business(userId);
    Long businessId = business.getBusinessId();
    Optional<Subscription> active =
        subscriptions.findFirstByBusinessBusinessIdAndStatus(businessId, ACTIVE);
    AdDtos.SubscriptionInfo info =
        active.map(item -> AdMappers.toInfo(item, usedSlots(item), clock.instant())).orElse(null);
    Instant now = clock.instant();
    AdDtos.PaymentItem pending =
        payments
            .findBySubscriptionBusinessBusinessIdAndStatusOrderByPaymentIdDesc(businessId, PENDING)
            .stream()
            .filter(payment -> hasLiveLink(payment, now))
            .findFirst()
            .map(this::withIssue)
            .orElse(null);
    boolean renewable =
        active
            .flatMap(
                item ->
                    windows.findFirstBySubscriptionSubscriptionIdAndStatus(
                        item.getSubscriptionId(), "OPEN"))
            .isPresent();
    long eligible =
        listings.findByBusinessUserUserIdOrderByListingIdDesc(userId).stream()
            .filter(listing -> ineligibleReason(listing) == null)
            .count();
    return new AdDtos.PartnerState(info, pending, renewable, eligible);
  }

  @Transactional(readOnly = true)
  public PageResponse<AdDtos.PaymentItem> payments(Long userId, Pageable pageable) {
    Page<Payment> page =
        payments.findBySubscriptionBusinessBusinessIdOrderByPaymentIdDesc(
            business(userId).getBusinessId(), pageable);
    Map<Long, PaymentIssue> latest = latestIssues(page.getContent());
    return PageResponse.from(
        page.map(payment -> AdMappers.toPayment(payment, latest.get(payment.getPaymentId()))));
  }

  // Nut "Toi da thanh toan, kiem tra lai": chu dong goi AdPaymentSyncService.reconcile hoi PayOS ngay
  public AdDtos.PaymentItem checkPayment(Long userId, long orderCode) {
    Payment payment = ownedPayment(userId, orderCode);
    // Cho phep kiem tra ca don dang PENDING lan don da CANCELLED (phong truong hop chuyen tien muon)
    if (PENDING.equals(payment.getStatus())
        || AdPaymentResultService.CANCELLED.equals(payment.getStatus())) {
      sync.reconcile(orderCode);
    }
    return withIssue(ownedPayment(userId, orderCode));
  }

  private AdDtos.PaymentItem withIssue(Payment payment) {
    return AdMappers.toPayment(payment, latestIssues(List.of(payment)).get(payment.getPaymentId()));
  }

  // Lay phieu su co moi nhat cho tung don thanh toan (tranh N+1 query)
  private Map<Long, PaymentIssue> latestIssues(Collection<Payment> items) {
    Map<Long, PaymentIssue> latest = new HashMap<>();
    if (!items.isEmpty()) {
      issues
          .findByPaymentPaymentIdInOrderByIssueIdDesc(
              items.stream().map(Payment::getPaymentId).toList())
          .forEach(issue -> latest.putIfAbsent(issue.getPayment().getPaymentId(), issue));
    }
    return latest;
  }

  // Trang ket qua goi polling vao day sau khi PayOS redirect ve: luon hoi lai PayOS, khong tin query string tren URL
  public AdDtos.PaymentItem paymentStatus(Long userId, long orderCode) {
    Payment payment = ownedPayment(userId, orderCode);
    if (PENDING.equals(payment.getStatus())) {
      try {
        sync.reconcile(orderCode);
      } catch (ApiException e) {
        // Neu PayOS tam loi mang: tra ve trang thai hien tai trong DB de FE tiep tuc poll lan sau
      }
    }
    return withIssue(ownedPayment(userId, orderCode));
  }

  // Doi tac bam "Huy don": kiem tra don dang PENDING roi goi AdPaymentSyncService.cancelByPartner
  public AdDtos.PaymentItem cancelPayment(Long userId, long orderCode) {
    Payment payment = ownedPayment(userId, orderCode);
    if (!PENDING.equals(payment.getStatus())) {
      throw new ApiException(HttpStatus.CONFLICT, "Đơn này không còn chờ thanh toán");
    }
    sync.cancelByPartner(orderCode);
    return withIssue(ownedPayment(userId, orderCode));
  }

  // ===== Mua goi va tao link QR PayOS =====

  public AdDtos.CheckoutResponse checkout(Long userId, Long packageId) {
    return checkout(userId, packageId, null);
  }

  public AdDtos.CheckoutResponse checkout(Long userId, Long packageId, String origin) {
    return startPayment(() -> prepareInitial(userId, packageId), origin);
  }

  public AdDtos.CheckoutResponse renew(Long userId) {
    return renew(userId, null);
  }

  public AdDtos.CheckoutResponse renew(Long userId, String origin) {
    return startPayment(() -> prepareRenewal(userId), origin);
  }

  // Luong tao don 3 buoc: (1) mo Transaction 1 luu don PENDING -> (2) goi mang PayOS NGOAI transaction -> (3) mo Transaction 2 luu checkoutUrl
  private AdDtos.CheckoutResponse startPayment(
      java.util.function.Supplier<Payment> prepare, String origin) {
    Payment payment;
    try {
      // Transaction 1: kiem tra dieu kien va INSERT ban ghi subscriptions + payments vao PostgreSQL
      payment = transaction.execute(status -> prepare.get());
    } catch (DataIntegrityViolationException e) {
      // Chan double-click tao 2 don cung luc bang unique constraint trong DB
      throw new ApiException(
          HttpStatus.CONFLICT, "Đơn đang được tạo, vui lòng thử lại sau giây lát");
    }
    // Neu don PENDING cu van con han link -> dung lai checkoutUrl cu, khong goi PayOS tao lai
    if (payment.getCheckoutUrl() != null) {
      return new AdDtos.CheckoutResponse(
          payment.getTransactionReference(), payment.getCheckoutUrl());
    }
    long orderCode = Long.parseLong(payment.getTransactionReference());
    // Xac dinh domain FE hop le (smarttravel.site hoac localhost:5173) de PayOS redirect ve dung trang
    String resultUrl = resolveWebBaseUrl(origin) + RESULT_PATH;
    PayOsGateway.PaymentLink link;
    try {
      // Buoc 2 (ngoai DB transaction): goi PayOsRestGateway.createLink tao ma QR tren PayOS
      link =
          gateway.createLink(
              orderCode,
              payment.getAmount().longValueExact(),
              "ST" + orderCode,
              resultUrl,
              resultUrl,
              payment.getLinkExpiresAt().getEpochSecond());
    } catch (ApiException e) {
      // Neu goi PayOS that bai -> chuyen payment sang FAILED va subscription sang CANCELLED
      markLinkFailed(payment.getPaymentId());
      throw e;
    }
    // Transaction 2: cap nhat payment_link_id va checkout_url do PayOS tra ve vao bang payments
    transaction.executeWithoutResult(
        status -> {
          Payment saved = payments.findById(payment.getPaymentId()).orElseThrow();
          saved.setPaymentLinkId(link.paymentLinkId());
          saved.setCheckoutUrl(link.checkoutUrl());
        });
    return new AdDtos.CheckoutResponse(payment.getTransactionReference(), link.checkoutUrl());
  }

  // Chon base URL redirect an toan theo whitelist domain (tranh bi open-redirect)
  private String resolveWebBaseUrl(String origin) {
    if (origin != null && !origin.isBlank()) {
      String clean = trimSlash(origin.trim());
      if (clean.equals("https://smarttravel.site")
          || clean.equals("https://www.smarttravel.site")
          || clean.equals("https://smarttravel-alpha.vercel.app")
          || clean.equals("http://localhost:5173")
          || clean.equals("http://127.0.0.1:5173")) {
        return clean;
      }
    }
    return trimSlash(properties.webUrl());
  }

  // Danh dau don FAILED khi khong tao duoc link thanh toan tren PayOS
  private void markLinkFailed(Long paymentId) {
    transaction.executeWithoutResult(
        status -> {
          Payment saved = payments.findById(paymentId).orElseThrow();
          saved.setStatus(AdPaymentResultService.FAILED);
          Subscription subscription = saved.getSubscription();
          if (PENDING.equals(subscription.getStatus())) {
            subscription.setStatus(AdPaymentResultService.CANCELLED);
            subscription.setCancelReason("Không tạo được link thanh toán");
          }
        });
  }

  // Chuan bi don mua moi: kiem tra ho so ACTIVE, chua co goi dang chay, co >= 1 dia diem duyet, goi dang mo ban
  private Payment prepareInitial(Long userId, Long packageId) {
    BusinessProfile business = activeBusiness(userId);
    Long businessId = business.getBusinessId();
    if (subscriptions.existsByBusinessBusinessIdAndStatus(businessId, ACTIVE)) {
      throw new ApiException(HttpStatus.CONFLICT, "Bạn đang có gói chạy, chỉ có thể gia hạn");
    }
    boolean hasEligible =
        listings.findByBusinessUserUserIdOrderByListingIdDesc(userId).stream()
            .anyMatch(listing -> ineligibleReason(listing) == null);
    if (!hasEligible) {
      throw new ApiException(
          HttpStatus.CONFLICT, "Bạn cần có ít nhất 1 địa điểm đã được duyệt trước khi mua gói");
    }
    AdPackage adPackage =
        packages
            .findById(packageId)
            .filter(item -> ACTIVE.equals(item.getStatus()))
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Gói không còn được bán"));

    // Kiem tra don PENDING cu: con han thi dung lai (neu trung goi), het han thi dong de tao don moi
    Optional<Payment> reusable = reuseOrClosePending(businessId);
    if (reusable.isPresent()) {
      AdPackage pendingPackage = reusable.get().getSubscription().getAdPackage();
      if (pendingPackage == null || !packageId.equals(pendingPackage.getPackageId())) {
        throw new ApiException(
            HttpStatus.CONFLICT,
            "Bạn đang có đơn chờ thanh toán, hãy huỷ đơn đó trước khi đổi gói");
      }
      return reusable.get();
    }

    // Luu snapshot thong tin goi vao bang subscriptions (status mac dinh PENDING)
    Instant now = clock.instant();
    Subscription subscription = new Subscription();
    subscription.setBusiness(business);
    subscription.setAdPackage(adPackage);
    subscription.setPackageName(adPackage.getName());
    subscription.setMaxPlaces(adPackage.getMaxPlaces());
    subscription.setDurationDays(adPackage.getDurationDays());
    subscription.setMonthlyFee(adPackage.getPrice());
    // Ngay tam (cot NOT NULL), se duoc cap nhat lai dung thoi diem thanh toan thanh cong
    subscription.setStartDate(now);
    subscription.setEndDate(now.plus(Duration.ofDays(adPackage.getDurationDays())));
    subscription = subscriptions.saveAndFlush(subscription);
    // Tao ban ghi payments (payment_type = INITIAL)
    return newPayment(subscription, business, AdPaymentResultService.INITIAL, null, now);
  }

  // Chuan bi don gia han: khoa goi dang ACTIVE, kiem tra cua so gia han OPEN, tao don RENEWAL
  private Payment prepareRenewal(Long userId) {
    BusinessProfile business = activeBusiness(userId);
    Subscription subscription =
        subscriptions
            .lockActiveByBusiness(business.getBusinessId())
            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "Bạn chưa có gói đang chạy"));
    SubscriptionRenewalWindow window =
        windows
            .findFirstBySubscriptionSubscriptionIdAndStatus(
                subscription.getSubscriptionId(), "OPEN")
            .orElseThrow(
                () ->
                    new ApiException(
                        HttpStatus.CONFLICT,
                        // So ngay do admin chinh o Cai dat he thong (rules.renewal_notice_days)
                        "Chỉ gia hạn được trong "
                            + settings.renewalNotice().toDays()
                            + " ngày cuối của gói"));
    Optional<Payment> reusable = reuseOrClosePending(business.getBusinessId());
    if (reusable.isPresent()) {
      return reusable.get();
    }
    return newPayment(
        subscription, business, AdPaymentResultService.RENEWAL, window, clock.instant());
  }

  // Don dang cho con han link thi tai su dung; don qua han link thi chuyen sang CANCELLED
  private Optional<Payment> reuseOrClosePending(Long businessId) {
    Instant now = clock.instant();
    for (Payment pending :
        payments.findBySubscriptionBusinessBusinessIdAndStatusOrderByPaymentIdDesc(
            businessId, PENDING)) {
      if (hasLiveLink(pending, now)) {
        return Optional.of(pending);
      }
      pending.setStatus(AdPaymentResultService.CANCELLED);
      Subscription subscription = pending.getSubscription();
      if (PENDING.equals(subscription.getStatus())) {
        subscription.setStatus(AdPaymentResultService.CANCELLED);
        subscription.setCancelReason("Đơn thanh toán đã hết hạn");
      }
    }
    payments.flush();
    return Optional.empty();
  }

  // Tao ban ghi Payment moi, sinh orderCode tu PostgreSQL sequence payos_order_code_seq va luu DB
  private Payment newPayment(
      Subscription subscription,
      BusinessProfile business,
      String type,
      SubscriptionRenewalWindow window,
      Instant now) {
    Payment payment = new Payment();
    payment.setSubscription(subscription);
    payment.setUser(business.getUser());
    payment.setAmount(subscription.getMonthlyFee());
    payment.setCurrency(subscription.getCurrency());
    payment.setPaymentGateway(AdPaymentResultService.GATEWAY);
    payment.setPaymentMethod("VIETQR");
    payment.setTransactionReference(String.valueOf(payments.nextOrderCode()));
    payment.setPaymentType(type);
    payment.setRenewalWindow(window);
    // Thoi han link QR (mac dinh 15 phut) do admin cau hinh trong Cai dat he thong
    payment.setLinkExpiresAt(now.plus(settings.paymentLinkTtl()));
    return payments.saveAndFlush(payment);
  }

  private static boolean hasLiveLink(Payment payment, Instant now) {
    return payment.getCheckoutUrl() != null
        && payment.getLinkExpiresAt() != null
        && now.isBefore(payment.getLinkExpiresAt());
  }

  // ===== Chọn địa điểm =====

  @Transactional(readOnly = true)
  public AdDtos.SlotsResponse slots(Long userId) {
    BusinessProfile business = business(userId);
    Optional<Subscription> active =
        subscriptions.findFirstByBusinessBusinessIdAndStatus(business.getBusinessId(), ACTIVE);
    Map<Long, Advertisement> current =
        active.map(item -> currentAds(item.getSubscriptionId())).orElse(Map.of());
    Map<Long, Advertisement> suspended =
        active.map(item -> suspendedAds(item.getSubscriptionId())).orElse(Map.of());
    Map<Long, Advertisement> rejected =
        active.map(item -> rejectedAds(item.getSubscriptionId())).orElse(Map.of());
    List<BusinessListing> mine = listings.findByBusinessUserUserIdOrderByListingIdDesc(userId);
    Map<Long, String> covers = covers(mine);
    List<AdDtos.SlotPlace> places =
        mine.stream()
            .map(
                listing -> {
                  Place place = listing.getPlace();
                  Advertisement ad = current.get(listing.getListingId());
                  Advertisement pastSuspended =
                      ad == null ? suspended.get(listing.getListingId()) : null;
                  Advertisement rejectedAd =
                      (ad == null && pastSuspended == null)
                          ? rejected.get(listing.getListingId())
                          : null;
                  String baseReason = ineligibleReason(listing);
                  boolean isSuspended =
                      (ad != null && SUSPENDED.equals(ad.getStatus())) || pastSuspended != null;
                  String suspendReason =
                      ad != null
                          ? ad.getSuspendReason()
                          : (pastSuspended == null ? null : pastSuspended.getSuspendReason());
                  boolean eligible = baseReason == null && pastSuspended == null;
                  String reason =
                      baseReason != null
                          ? baseReason
                          : (pastSuspended != null
                              ? "Quảng cáo đã bị quản trị viên gỡ trong gói này"
                              : null);
                  String adStatus =
                      ad != null
                          ? ad.getStatus()
                          : (pastSuspended != null
                              ? SUSPENDED
                              : (rejectedAd != null ? REJECTED : null));
                  String bannerUrl =
                      ad != null
                          ? ad.getImageUrl()
                          : (rejectedAd != null ? rejectedAd.getImageUrl() : null);
                  String rejectReason =
                      rejectedAd != null ? rejectedAd.getSuspendReason() : null;
                  return new AdDtos.SlotPlace(
                      listing.getListingId(),
                      place.getPlaceId(),
                      place.getName(),
                      place.getAddress(),
                      place.getProvince() == null ? null : place.getProvince().getName(),
                      covers.get(place.getPlaceId()),
                      eligible,
                      reason,
                      ad != null,
                      isSuspended,
                      suspendReason,
                      adStatus,
                      bannerUrl,
                      rejectReason);
                })
            .toList();
    return new AdDtos.SlotsResponse(active.map(Subscription::getMaxPlaces).orElse(0), places);
  }

  @Transactional
  public AdDtos.SlotsResponse saveSlots(Long userId, List<Long> listingIds) {
    return saveSlotItems(
        userId, listingIds.stream().map(id -> new AdDtos.SlotItem(id, null)).toList());
  }

  @Transactional
  public AdDtos.SlotsResponse saveSlotItems(Long userId, List<AdDtos.SlotItem> items) {
    BusinessProfile business = activeBusiness(userId);
    Subscription subscription =
        subscriptions
            .lockActiveByBusiness(business.getBusinessId())
            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "Bạn chưa có gói đang chạy"));
    Map<Long, String> wantedBanners = new LinkedHashMap<>();
    for (AdDtos.SlotItem item : items) {
      String banner =
          item.bannerUrl() != null && !item.bannerUrl().isBlank()
              ? item.bannerUrl().trim()
              : null;
      if (wantedBanners.containsKey(item.listingId())) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "Danh sách địa điểm bị trùng");
      }
      wantedBanners.put(item.listingId(), banner);
    }
    if (wantedBanners.size() > subscription.getMaxPlaces()) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "Gói của bạn chỉ quảng cáo được tối đa " + subscription.getMaxPlaces() + " địa điểm");
    }

    Instant now = clock.instant();
    Map<Long, Advertisement> current = currentAds(subscription.getSubscriptionId());
    Map<Long, Advertisement> suspended = suspendedAds(subscription.getSubscriptionId());
    Map<Long, BusinessListing> mine =
        listings.findByBusinessUserUserIdOrderByListingIdDesc(userId).stream()
            .collect(Collectors.toMap(BusinessListing::getListingId, Function.identity()));

    List<Long> toCreateIds = new ArrayList<>();
    for (Long listingId : wantedBanners.keySet()) {
      if (current.containsKey(listingId)) {
        continue;
      }
      BusinessListing listing = mine.get(listingId);
      if (listing == null) {
        throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy địa điểm");
      }
      if (suspended.containsKey(listingId)) {
        throw new ApiException(
            HttpStatus.CONFLICT,
            "\""
                + listing.getPlace().getName()
                + "\": Quảng cáo của địa điểm này đã bị quản trị viên gỡ, không thể chọn lại trong gói hiện tại");
      }
      String reason = ineligibleReason(listing);
      if (reason != null) {
        throw new ApiException(
            HttpStatus.CONFLICT, "\"" + listing.getPlace().getName() + "\": " + reason);
      }
      toCreateIds.add(listingId);
    }

    current.forEach(
        (listingId, ad) -> {
          if (!wantedBanners.containsKey(listingId)) {
            if (SUSPENDED.equals(ad.getStatus())
                && (ad.getSuspendReason() == null || ad.getSuspendReason().isBlank())) {
              ad.setSuspendReason("Quảng cáo đã bị quản trị viên gỡ");
            }
            ad.setStatus("EXPIRED");
            ad.setEndAt(
                ad.getStartAt() != null && !now.isAfter(ad.getStartAt())
                    ? ad.getStartAt().plusNanos(1_000)
                    : now);
          }
        });
    advertisements.flush();

    List<String> submittedPlaces = new ArrayList<>();
    current.forEach(
        (listingId, existing) -> {
          if (!wantedBanners.containsKey(listingId) || SUSPENDED.equals(existing.getStatus())) {
            return;
          }
          String bannerUrl = wantedBanners.get(listingId);
          String currentUrl =
              existing.getImageUrl() != null && !existing.getImageUrl().isBlank()
                  ? existing.getImageUrl()
                  : null;
          if (!Objects.equals(currentUrl, bannerUrl)) {
            if (bannerUrl == null) {
              existing.setImageUrl(null);
              existing.setStatus(PUBLISHED);
              existing.setSuspendReason(null);
            } else {
              existing.setImageUrl(bannerUrl);
              existing.setStatus(PENDING);
              existing.setSuspendReason(null);
              submittedPlaces.add(existing.getListing().getPlace().getName());
            }
          }
        });

    for (Long listingId : toCreateIds) {
      BusinessListing listing = mine.get(listingId);
      String bannerUrl = wantedBanners.get(listingId);
      Advertisement ad = new Advertisement();
      ad.setListing(listing);
      ad.setSubscription(subscription);
      ad.setTitle(listing.getPlace().getName());
      ad.setImageUrl(bannerUrl);
      ad.setStatus(bannerUrl != null ? PENDING : PUBLISHED);
      ad.setStartAt(now);
      ad.setEndAt(subscription.getEndDate());
      advertisements.save(ad);
      if (bannerUrl != null) {
        submittedPlaces.add(listing.getPlace().getName());
      }
    }
    advertisements.flush();

    if (!submittedPlaces.isEmpty()) {
      String message =
          submittedPlaces.size() == 1
              ? "Đối tác \""
                  + business.getBusinessName()
                  + "\" gửi banner riêng cho \""
                  + submittedPlaces.get(0)
                  + "\"."
              : "Đối tác \""
                  + business.getBusinessName()
                  + "\" gửi "
                  + submittedPlaces.size()
                  + " banner quảng cáo cần duyệt.";
      notifications.notifyAdmins(
          new Notice(
              "AD_SUBMITTED",
              "Có banner quảng cáo chờ duyệt",
              message,
              ADMIN_ADS,
              Map.of("businessId", business.getBusinessId(), "count", submittedPlaces.size())),
          userId);
    } else {
      notifications.refreshAdmins(
          new Notice(
              "AD_SLOTS_UPDATED",
              "",
              "",
              ADMIN_ADS,
              Map.of("businessId", business.getBusinessId())));
    }
    notifications.refreshUser(
        userId,
        new Notice(
            "AD_SLOTS_UPDATED",
            "",
            "",
            "/partner/ads",
            Map.of("businessId", business.getBusinessId())));
    notifications.refreshEveryone(
        new Notice(
            "AD_FEATURED_CHANGED",
            "",
            "",
            "/",
            Map.of("businessId", business.getBusinessId())));
    return slots(userId);
  }

  // ===== Helpers =====

  /** null = đủ điều kiện quảng cáo */
  private static String ineligibleReason(BusinessListing listing) {
    if (!APPROVED.equals(listing.getStatus())) {
      return switch (listing.getStatus()) {
        case "PENDING" -> "Chờ duyệt";
        case "REJECTED" -> "Bị từ chối";
        default -> "Đang tạm ẩn";
      };
    }
    return ACTIVE.equals(listing.getPlace().getStatus()) ? null : "Địa điểm đang tạm ngưng";
  }

  private Map<Long, Advertisement> currentAds(Long subscriptionId) {
    return advertisements
        .findBySubscriptionSubscriptionIdAndStatusIn(
            subscriptionId, AdSubscriptionOps.SLOT_STATUSES)
        .stream()
        .collect(Collectors.toMap(ad -> ad.getListing().getListingId(), Function.identity()));
  }

  private Map<Long, Advertisement> suspendedAds(Long subscriptionId) {
    Map<Long, Advertisement> result = new HashMap<>();
    for (Advertisement ad :
        advertisements
            .findBySubscriptionSubscriptionIdAndSuspendReasonIsNotNullOrderByAdvertisementIdDesc(
                subscriptionId)) {
      if (REJECTED.equals(ad.getStatus())) {
        continue;
      }
      result.putIfAbsent(ad.getListing().getListingId(), ad);
    }
    return result;
  }

  private Map<Long, Advertisement> rejectedAds(Long subscriptionId) {
    Map<Long, Advertisement> result = new HashMap<>();
    for (Advertisement ad :
        advertisements
            .findBySubscriptionSubscriptionIdAndSuspendReasonIsNotNullOrderByAdvertisementIdDesc(
                subscriptionId)) {
      if (REJECTED.equals(ad.getStatus())) {
        result.putIfAbsent(ad.getListing().getListingId(), ad);
      }
    }
    return result;
  }

  private long usedSlots(Subscription subscription) {
    return advertisements
        .findBySubscriptionSubscriptionIdAndStatusIn(
            subscription.getSubscriptionId(), AdSubscriptionOps.SLOT_STATUSES)
        .size();
  }

  private Map<Long, String> covers(List<BusinessListing> mine) {
    List<Long> placeIds = mine.stream().map(item -> item.getPlace().getPlaceId()).toList();
    Map<Long, String> covers = new HashMap<>();
    if (!placeIds.isEmpty()) {
      for (PlaceImage image : images.findForPlaces(placeIds)) {
        covers.putIfAbsent(image.getPlace().getPlaceId(), image.getImageUrl());
      }
    }
    return covers;
  }

  private Payment ownedPayment(Long userId, long orderCode) {
    return payments
        .findByPaymentGatewayAndTransactionReference(
            AdPaymentResultService.GATEWAY, String.valueOf(orderCode))
        .filter(
            payment -> payment.getSubscription().getBusiness().getUser().getUserId().equals(userId))
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn thanh toán"));
  }

  private BusinessProfile business(Long userId) {
    return profiles
        .findByUserUserId(userId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Bạn chưa có hồ sơ đối tác"));
  }

  private BusinessProfile activeBusiness(Long userId) {
    BusinessProfile business = business(userId);
    if (!ACTIVE.equals(business.getStatus())) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Hồ sơ đối tác chưa hoạt động");
    }
    return business;
  }

  private static String trimSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}
