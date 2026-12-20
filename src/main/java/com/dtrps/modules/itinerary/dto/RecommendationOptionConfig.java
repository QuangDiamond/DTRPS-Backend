package com.dtrps.modules.itinerary.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Typed metadata attached to a single catalogue option. */
public record RecommendationOptionConfig(
    @Size(max = 500) String semanticPhrase,
    @Size(max = 50) List<@NotBlank @Size(max = 80) String> categoryCodes,
    @Size(max = 50) List<@NotBlank @Size(max = 100) String> matchingKeywords,
    @Min(1) @Max(20) Integer placesPerDay,
    @Size(max = 300) String recommendationReason,
    @Size(max = 300) String recommendationCaution,
    @PositiveOrZero BigDecimal budgetUpperBound,
    @Size(max = 50) List<@NotBlank @Size(max = 80) String> excludedCategoryCodes,
    boolean limitedMobility,
    @Size(max = 50) String defaultDiningStyle) {
  public RecommendationOptionConfig {
    semanticPhrase = clean(semanticPhrase);
    recommendationReason = clean(recommendationReason);
    recommendationCaution = clean(recommendationCaution);
    defaultDiningStyle = clean(defaultDiningStyle);
    categoryCodes = cleanList(categoryCodes);
    matchingKeywords = cleanList(matchingKeywords);
    excludedCategoryCodes = cleanList(excludedCategoryCodes);
  }

  private static String clean(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static List<String> cleanList(List<String> values) {
    return values == null ? List.of() : values.stream()
        .map(value -> value == null ? "" : value.strip()).distinct().toList();
  }
}
