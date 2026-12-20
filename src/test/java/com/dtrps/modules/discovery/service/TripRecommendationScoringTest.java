package com.dtrps.modules.discovery.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dtrps.modules.discovery.repository.RecommendationCandidateRepository;
import com.dtrps.modules.discovery.repository.RecommendationCandidateRepository.Candidate;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.poi.repository.PlaceReviewRepository;
import com.dtrps.modules.admin.dto.SettingsDtos.RecommendationSettings;
import com.dtrps.modules.admin.dto.SettingsDtos.RecommendationWeights;
import com.dtrps.modules.admin.service.SystemSettingsService;
import com.dtrps.modules.discovery.service.PlanProfileResolver.PlanProfile;
import com.dtrps.modules.itinerary.dto.TripRecommendationOptions;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TripRecommendationScoringTest {
  private final PlaceScorer scorer = new PlaceScorer();

  @ParameterizedTest
  @CsvSource({
      "VEGETARIAN, Không có đồ chay, false",
      "LOCAL, Không còn bán cơm tấm, false",
      "INTERNATIONAL, Ngừng phục vụ sushi, false",
      "SEAFOOD, Chưa phục vụ hải sản, false",
      "BUFFET, Không tổ chức buffet, false",
      "FAST_FOOD, Không bán burger, false",
      "PASTRIES, Không có bánh ngọt, false",
      "VEGETARIAN, 'Không có buffet, nhưng có món chay', true",
      "SEAFOOD, 'Không có món chay, phục vụ hải sản', true",
      "PASTRIES, Không gian đẹp và có bánh ngọt, true",
      "BUFFET, Buffet không còn phục vụ, false"
  })
  void diningFilterRespectsNegation(String style, String description, boolean expected) {
    assertThat(RecommendationService.matchesDiningStyle(
        seedPattern(style), "Quán A", description, "LOCAL".equals(style))).isEqualTo(expected);
  }

  @Test
  void explicitDenialOverridesDiningMatchFromName() {
    assertThat(RecommendationService.matchesDiningStyle(
        seedPattern("SEAFOOD"), "Quán hải sản A", "Đã ngừng phục vụ hải sản", false)).isFalse();
  }

  private java.util.regex.Pattern seedPattern(String code) {
    return RecommendationService.diningPattern(RecommendationCatalogueFixture.SEED.get("DINING_STYLE", code)
        .matchingKeywords());
  }

  @Test
  void dynamicallyConfiguredDiningKeywordsAreLiteral() {
    var pattern = RecommendationService.diningPattern(List.of("kimchi", "bibimbap", "Hàn (BBQ)", "bibim+bap"));
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Có món Hàn (BBQ)", false)).isTrue();
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Có bibimbap", false)).isTrue();
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Có bibim+bap", false)).isTrue();
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Đã ngừng bán kimchi", false)).isFalse();
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Không có kimchi, nhưng có bibimbap", false)).isTrue();
    assertThat(RecommendationService.matchesDiningStyle(pattern, "", "Nhà hàng Hải Sản", false)).isFalse();
  }

  @Test
  void preferenceChangesRankBetweenRelevantAndAffordablePlaces() {
    Candidate relevant = candidate(1L, "heritage", 0.60, 400_000);
    Candidate affordable = candidate(2L, "park", 0.425, 0);

    assertThat(score(relevant, "DEFAULT").score()).isGreaterThan(
        score(affordable, "DEFAULT").score());
    assertThat(score(relevant, "PLACE").score()).isGreaterThan(
        score(affordable, "PLACE").score());
    assertThat(score(relevant, "BUDGET").score()).isLessThan(
        score(affordable, "BUDGET").score());
  }

  @Test
  void mapsMultipleTransportModesAndPreservesLegacyChoice() {
    var options = new TripRecommendationOptions(List.of("hanoi"), null, "ANY", List.of(),
        "DEFAULT", List.of("walk", "motorbike"));
    var trip = new PlanProfile(1L, "Hà Nội", 1, 1, BigDecimal.valueOf(100_000), "VND",
        "BALANCED", List.of(), List.of(), null, List.of(), List.of(), Set.of(), options, RecommendationCatalogueFixture.SEED);
    var builder = new PreferenceQueryBuilder();

    assertThat(builder.build(trip)).contains("đi bộ", "đi xe máy").doesNotContain("đi ô tô");
    assertThat(builder.build(profile("DEFAULT"))).contains("đi ô tô");
  }

  @Test
  void budgetPriorityStillAppliesWithoutCosineSimilarity() {
    Candidate free = candidate(1L, "park", null, 0);
    assertThat(score(free, "BUDGET").score()).isEqualTo(0.7692);
    assertThat(score(free, "DEFAULT").score()).isEqualTo(0.5);
  }

  @Test
  void usesStarRatingEvenWithoutEmbeddingAndIgnoresUnavailableSignals() {
    Candidate place = candidate(1L, "park", null, 0);
    var ratingsOnly = new RecommendationWeights(0, 0, 0, 100);

    var score = scorer.score(place, profile("DEFAULT"), ratingsOnly, 4.5);
    assertThat(score.score()).isEqualTo(0.9);
    assertThat(score.breakdown().ratingScore()).isEqualTo(0.9);
    assertThat(scorer.score(place, profile("DEFAULT"), ratingsOnly, null).score()).isEqualTo(0.5);
  }

  private PlaceScorer.ScoredCandidate score(Candidate candidate, String priority) {
    return scorer.score(candidate, profile(priority), RecommendationSettings.DEFAULTS.weightsFor(priority), null);
  }

  @ParameterizedTest
  @CsvSource({
      "VEGETARIAN, Có món chay",
      "LOCAL, Phục vụ đặc sản Ninh Bình",
      "INTERNATIONAL, Phục vụ sushi",
      "SEAFOOD, Nhà hàng Hải Sản",
      "BUFFET, Tiệc ăn tự chọn",
      "FAST_FOOD, Gà rán",
      "PASTRIES, Bánh ngọt và croissant",
      "SEAFOOD+BUFFET, Nhà hàng Hải Sản"
  })
  void queriesAllTripProvincesAndKeepsOnlyMatchingDiningAndLodging(String dining, String description) {
    boolean multiple = dining.contains("+");
    var options = new TripRecommendationOptions(List.of("hanoi", "ninhbinh"), "car",
        multiple ? null : dining, List.of("homestay"), "DEFAULT", null,
        multiple ? List.of(dining.split("\\+")) : null);
    var profile = new PlanProfile(1L, "Hà Nội", 2, 2, BigDecimal.valueOf(1_000_000), "VND",
        "BALANCED", List.of(), List.of(), null, List.of(), List.of(), Set.of(), options, RecommendationCatalogueFixture.SEED);
    var profiles = mock(PlanProfileResolver.class);
    var gateway = mock(EmbeddingGateway.class);
    var repository = mock(RecommendationCandidateRepository.class);
    var images = mock(PlaceImageRepository.class);
    var reviews = mock(PlaceReviewRepository.class);
    var settings = mock(SystemSettingsService.class);
    var ratingsOnly = new RecommendationWeights(0, 0, 0, 100);
    when(settings.recommendationSettings()).thenReturn(new RecommendationSettings(ratingsOnly, ratingsOnly, ratingsOnly));
    when(reviews.ratingsFor(multiple ? List.of(1L, 2L, 4L, 6L) : List.of(1L, 2L, 4L)))
        .thenReturn(List.<Object[]>of(new Object[] {2L, 4.5, 2L}));
    var queryBuilder = new PreferenceQueryBuilder();
    when(profiles.resolve(1L, 1L)).thenReturn(profile);
    var candidates = new ArrayList<>(List.of(
        candidate(1L, "heritage", 0.50, 0),
        grouped(2L, "restaurant", "fnb", description, "Ninh Bình"),
        grouped(3L, "restaurant", "fnb", "Không gian yên tĩnh", "Hà Nội"),
        grouped(4L, "homestay", "lodging", "Gần trung tâm", "Ninh Bình"),
        grouped(5L, "hotel", "lodging", "Gần trung tâm", "Hà Nội")));
    if (multiple) candidates.add(grouped(6L, "restaurant", "fnb", "Tiệc buffet", "Hà Nội"));
    when(repository.findTripCandidates(1L, 1L, options.provinceCodes(), null)).thenReturn(candidates);

    var response = new RecommendationService(profiles, queryBuilder, gateway, repository,
        scorer, new RecommendationExplainer(), images, reviews, settings).recommend(1L, 1L);

    assertThat(response.items()).extracting(RecommendationService.RecommendedPlace::placeId)
        .containsExactlyElementsOf(multiple ? List.of(2L, 1L, 4L, 6L) : List.of(2L, 1L, 4L));
    assertThat(response.items().getFirst().breakdown().ratingScore()).isEqualTo(0.9);
    assertThat(response.degraded()).isFalse();
    verifyNoInteractions(gateway);
    assertThat(response.items()).filteredOn(item -> Long.valueOf(2L).equals(item.placeId()))
        .allSatisfy(item -> {
          assertThat(item.categoryGroup()).isEqualTo("fnb");
          assertThat(item.province()).isEqualTo("Ninh Bình");
        });
  }

  private Candidate grouped(long id, String category, String group, String text, String province) {
    return new Candidate(id, "Place " + id, "", category, Set.of(category), null,
        null, null, null, 0.45, false, text, province, group);
  }

  private Candidate candidate(long id, String category, Double cosine, int price) {
    return new Candidate(id, "Place " + id, "", category, Set.of(category), "TICKET",
        BigDecimal.valueOf(price), null, null, cosine, false, "");
  }

  private PlanProfile profile(String priority) {
    return new PlanProfile(1L, "Hà Nội", 1, 1, BigDecimal.valueOf(100_000), "VND",
        "BALANCED", List.of("heritage"), List.of("Di tích"), null, List.of(),
        List.of(), Set.of(), new TripRecommendationOptions(
            List.of("hanoi", "ninhbinh"), "car", "ANY", List.of(), priority), RecommendationCatalogueFixture.SEED);
  }
}
