package com.dtrps.modules.discovery.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dtrps.modules.discovery.repository.RecommendationCandidateRepository;
import com.dtrps.modules.discovery.repository.RecommendationCandidateRepository.Candidate;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.discovery.service.PlanProfileResolver.PlanProfile;
import com.dtrps.modules.itinerary.dto.TripRecommendationOptions;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TripRecommendationScoringTest {
  private final PlaceScorer scorer = new PlaceScorer();

  @Test
  void preferenceChangesRankBetweenRelevantAndAffordablePlaces() {
    Candidate relevant = candidate(1L, "heritage", 0.60, 400_000);
    Candidate affordable = candidate(2L, "park", 0.425, 0);

    assertThat(scorer.score(relevant, profile("DEFAULT")).score()).isGreaterThan(
        scorer.score(affordable, profile("DEFAULT")).score());
    assertThat(scorer.score(relevant, profile("PLACE")).score()).isGreaterThan(
        scorer.score(affordable, profile("PLACE")).score());
    assertThat(scorer.score(relevant, profile("BUDGET")).score()).isLessThan(
        scorer.score(affordable, profile("BUDGET")).score());
  }

  @Test
  void mapsMultipleTransportModesAndPreservesLegacyChoice() {
    var options = new TripRecommendationOptions(List.of("hanoi"), null, "ANY", List.of(),
        "DEFAULT", List.of("walk", "motorbike"));
    var trip = new PlanProfile(1L, "Hà Nội", 1, 1, BigDecimal.valueOf(100_000), "VND",
        "BALANCED", List.of(), List.of(), null, List.of(), List.of(), Set.of(), options);
    var builder = new PreferenceQueryBuilder();

    assertThat(builder.build(trip)).contains("đi bộ", "hoặc đi xe máy").doesNotContain("đi ô tô");
    assertThat(builder.build(profile("DEFAULT"))).contains("đi ô tô");
  }

  @Test
  void budgetPriorityStillAppliesWithoutCosineSimilarity() {
    Candidate free = candidate(1L, "park", null, 0);
    assertThat(scorer.score(free, profile("BUDGET")).score()).isEqualTo(0.7692);
    assertThat(scorer.score(free, profile("DEFAULT")).score()).isEqualTo(0.5);
  }

  @Test
  void queriesAllTripProvincesAndKeepsOnlyMatchingDiningAndLodging() {
    var options = new TripRecommendationOptions(List.of("hanoi", "ninhbinh"), "car",
        "VEGETARIAN", List.of("homestay"), "DEFAULT");
    var profile = new PlanProfile(1L, "Hà Nội", 2, 2, BigDecimal.valueOf(1_000_000), "VND",
        "BALANCED", List.of(), List.of(), null, List.of(), List.of(), Set.of(), options);
    var profiles = mock(PlanProfileResolver.class);
    var gateway = mock(EmbeddingGateway.class);
    var repository = mock(RecommendationCandidateRepository.class);
    var images = mock(PlaceImageRepository.class);
    var queryBuilder = new PreferenceQueryBuilder();
    var queryVector = new float[1536];
    when(profiles.resolve(1L, 1L)).thenReturn(profile);
    when(gateway.embed(queryBuilder.build(profile))).thenReturn(queryVector);
    when(repository.findTripCandidates(1L, 1L, options.provinceCodes(), queryVector)).thenReturn(List.of(
        candidate(1L, "heritage", 0.50, 0),
        grouped(2L, "restaurant", "fnb", "Có món chay", "Ninh Bình"),
        grouped(3L, "restaurant", "fnb", "Đặc sản nướng", "Hà Nội"),
        grouped(4L, "homestay", "lodging", "Gần trung tâm", "Ninh Bình"),
        grouped(5L, "hotel", "lodging", "Gần trung tâm", "Hà Nội")));

    var response = new RecommendationService(profiles, queryBuilder, gateway, repository,
        scorer, new RecommendationExplainer(), images).recommend(1L, 1L);

    assertThat(response.items()).extracting(RecommendationService.RecommendedPlace::placeId)
        .containsExactlyInAnyOrder(1L, 2L, 4L);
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
            List.of("hanoi", "ninhbinh"), "car", "ANY", List.of(), priority));
  }
}
