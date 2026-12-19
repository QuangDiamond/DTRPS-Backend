package com.dtrps.modules.poi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.dtrps.common.PageResponse;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.entity.TripFeedback;
import com.dtrps.modules.itinerary.repository.TripFeedbackRepository;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.poi.dto.AdminReviewDtos;
import com.dtrps.modules.poi.entity.Place;
import com.dtrps.modules.poi.entity.PlaceReview;
import com.dtrps.modules.poi.repository.PlaceReviewImageRepository;
import com.dtrps.modules.poi.repository.PlaceReviewReportRepository;
import com.dtrps.modules.poi.repository.PlaceReviewRepository;
import com.dtrps.modules.user.entity.User;
import com.dtrps.modules.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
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

/**
 * Unit test AdminReviewService.placeReviews / tripFeedback, ReviewReportService.reportedByMe,
 * ReferenceDataService.groupRank, PlaceDetailsService.tooManyImages — sheet Poi, UTC063–UTC074 trong
 * Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class PoiLookupTest {
  private static final Pageable PAGE = PageRequest.of(0, 10);

  private static User author() {
    User user = new User();
    user.setUserId(9L);
    user.setFullName("Nguyễn Văn A");
    user.setEmail("a@gmail.com");
    return user;
  }

  @Nested
  @DisplayName("AdminReviewService.placeReviews / tripFeedback")
  class AdminReviews {
    @Mock private PlaceReviewRepository reviews;
    @Mock private PlaceReviewImageRepository reviewImages;
    @Mock private TripFeedbackRepository feedback;
    @Mock private PlaceReviewReportRepository reports;
    @Mock private ReviewReportResolver resolver;
    @Mock private AuditService auditService;
    @Mock private NotificationService notifications;

    private AdminReviewService service() {
      return new AdminReviewService(
          reviews,
          reviewImages,
          feedback,
          reports,
          resolver,
          auditService,
          notifications,
          Clock.fixed(Instant.parse("2026-11-19T03:00:00Z"), ZoneOffset.UTC));
    }

    private static AdminReviewService.PlaceReviewFilter placeFilter(String keyword, String status) {
      return new AdminReviewService.PlaceReviewFilter(
          keyword, null, null, status, null, null, null, null, null, null);
    }

    @Test
    @DisplayName("UTC063 One VISIBLE review matching the filter → page of 1 with author, place, rating and comment")
    void placeReviewsPage() {
      Place place = new Place();
      place.setPlaceId(101L);
      place.setName("Bảo tàng Chăm");
      PlaceReview review = new PlaceReview();
      review.setReviewId(60L);
      review.setUser(author());
      review.setPlace(place);
      review.setRating((short) 5);
      review.setComment("Rất đẹp");
      review.setStatus("VISIBLE");
      when(reviews.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(review), PAGE, 1));

      PageResponse<AdminReviewDtos.PlaceReviewItem> result =
          service().placeReviews(placeFilter("đẹp", "visible"), PAGE);

      assertThat(result.total()).isEqualTo(1);
      AdminReviewDtos.PlaceReviewItem item = result.items().get(0);
      assertThat(item.comment()).isEqualTo("Rất đẹp");
      assertThat(item.place().name()).isEqualTo("Bảo tàng Chăm");
      assertThat(item.author().email()).isEqualTo("a@gmail.com");
      assertThat(item.rating()).isEqualTo((short) 5);
    }

    @Test
    @DisplayName("UTC064 No review matches → empty page with total 0")
    void placeReviewsEmpty() {
      when(reviews.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(), PAGE, 0));

      PageResponse<AdminReviewDtos.PlaceReviewItem> result =
          service().placeReviews(placeFilter(null, null), PAGE);

      assertThat(result.total()).isZero();
      assertThat(result.items()).isEmpty();
    }

    @Test
    @DisplayName("UTC065 One trip feedback → item shows the trip title, destination, rating and author")
    void tripFeedbackPage() {
      TravelPlan plan = new TravelPlan();
      plan.setPlanId(1L);
      plan.setTitle("Đà Nẵng 3 ngày");
      plan.setDestination("Đà Nẵng");
      plan.setStartDate(LocalDate.of(2026, 12, 1));
      plan.setEndDate(LocalDate.of(2026, 12, 3));
      TripFeedback item = new TripFeedback();
      item.setFeedbackId(4L);
      item.setUser(author());
      item.setPlan(plan);
      item.setRating((short) 4);
      item.setComment("Chuyến đi tốt");
      when(feedback.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(item), PAGE, 1));

      PageResponse<AdminReviewDtos.TripFeedbackItem> result =
          service()
              .tripFeedback(
                  new AdminReviewService.TripFeedbackFilter("đà nẵng", null, null, null, null), PAGE);

      assertThat(result.total()).isEqualTo(1);
      assertThat(result.items().get(0).plan().title()).isEqualTo("Đà Nẵng 3 ngày");
      assertThat(result.items().get(0).rating()).isEqualTo((short) 4);
    }

    @Test
    @DisplayName("UTC066 No trip feedback matches → empty page")
    void tripFeedbackEmpty() {
      when(feedback.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(), PAGE, 0));

      PageResponse<AdminReviewDtos.TripFeedbackItem> result =
          service()
              .tripFeedback(new AdminReviewService.TripFeedbackFilter(null, 1, 2, null, null), PAGE);

      assertThat(result.items()).isEmpty();
    }
  }

  @Nested
  @DisplayName("ReviewReportService.reportedByMe")
  class ReportedByMe {
    @Mock private PlaceReviewRepository reviews;
    @Mock private PlaceReviewReportRepository reports;
    @Mock private UserRepository users;
    @Mock private AdminReviewService adminReviews;
    @Mock private ReviewReportResolver resolver;
    @Mock private AuditService auditService;
    @Mock private NotificationService notifications;

    private ReviewReportService service() {
      return new ReviewReportService(
          reviews, reports, users, adminReviews, resolver, auditService, notifications);
    }

    @Test
    @DisplayName("UTC067 User reported 2 reviews of place 101 → their ids returned so the UI shows \"Đã báo cáo\"")
    void returnsReportedIds() {
      when(reports.reviewIdsReportedBy(9L, 101L)).thenReturn(List.of(60L, 61L));

      assertThat(service().reportedByMe(9L, 101L)).containsExactly(60L, 61L);
    }

    @Test
    @DisplayName("UTC068 User reported nothing at this place → empty list")
    void nothingReported() {
      when(reports.reviewIdsReportedBy(9L, 101L)).thenReturn(List.of());

      assertThat(service().reportedByMe(9L, 101L)).isEmpty();
    }
  }

  @Nested
  @DisplayName("ReferenceDataService.groupRank / PlaceDetailsService.tooManyImages")
  class StaticHelpers {
    @Test
    @DisplayName("UTC069 Group \"lodging\" → rank 0 (shown first)")
    void firstGroup() {
      assertThat(ReferenceDataService.groupRank("lodging")).isZero();
    }

    @Test
    @DisplayName("UTC070 Group \"shopping\" (last known) → rank 3")
    void lastKnownGroup() {
      assertThat(ReferenceDataService.groupRank("shopping")).isEqualTo(3);
    }

    @Test
    @DisplayName("UTC071 Unknown group code → rank 4, after every known group")
    void unknownGroup() {
      assertThat(ReferenceDataService.groupRank("spa"))
          .isEqualTo(ReferenceDataService.GROUP_ORDER.size());
    }

    @Test
    @DisplayName("UTC072 Null group code → treated as unknown, no exception")
    void nullGroup() {
      assertThat(ReferenceDataService.groupRank(null))
          .isEqualTo(ReferenceDataService.GROUP_ORDER.size());
    }

    @Test
    @DisplayName("UTC073 Limit of 10 photos → message names the limit")
    void tooManyImagesMessage() {
      assertThat(PlaceDetailsService.tooManyImages(10)).contains("10");
    }

    @Test
    @DisplayName("UTC074 Limit of 1 photo → message names the limit of 1")
    void tooManyImagesMessageBoundary() {
      assertThat(PlaceDetailsService.tooManyImages(1)).contains("1");
    }
  }
}
