package com.dtrps.modules.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;

public record TripRecommendationOptions(
    @NotEmpty @Size(max = 34) List<@NotBlank @Size(max = 50) String> provinceCodes,
    @Pattern(regexp = "car|motorbike|walk|bus|train|plane") String transport,
    @Pattern(regexp = "ANY|" + TripRecommendationOptions.DINING_STYLE_CODES) String dining,
    @Size(max = 20) List<@NotBlank @Size(max = 50) String> lodgingCodes,
    @Pattern(regexp = "DEFAULT|PLACE|BUDGET") String priority,
    @Size(min = 1, max = 3) List<@NotBlank @Pattern(regexp = "walk|car|motorbike") String> transports,
    @Size(max = 7) List<@NotBlank @Pattern(regexp = TripRecommendationOptions.DINING_STYLE_CODES) String> diningStyles) {

  static final String DINING_STYLE_CODES = "VEGETARIAN|LOCAL|INTERNATIONAL|SEAFOOD|BUFFET|FAST_FOOD|PASTRIES";

  public TripRecommendationOptions(List<String> provinceCodes, String transport, String dining,
      List<String> lodgingCodes, String priority) {
    this(provinceCodes, transport, dining, lodgingCodes, priority, null, null);
  }

  public TripRecommendationOptions(List<String> provinceCodes, String transport, String dining,
      List<String> lodgingCodes, String priority, List<String> transports) {
    this(provinceCodes, transport, dining, lodgingCodes, priority, transports, null);
  }

  public List<String> selectedDiningStyles() {
    if (diningStyles != null) return diningStyles.stream().distinct().toList();
    return dining == null || "ANY".equals(dining) ? List.of() : List.of(dining);
  }

  public List<String> selectedTransports() {
    if (transports != null) return transports.stream().distinct().toList();
    return transport == null ? List.of() : List.of(transport);
  }

  public TripRecommendationOptions {
    provinceCodes = provinceCodes == null ? List.of() : provinceCodes.stream()
        .map(code -> Objects.toString(code, "").trim()).distinct().toList();
    lodgingCodes = lodgingCodes == null ? List.of() : lodgingCodes.stream()
        .map(code -> Objects.toString(code, "").trim()).distinct().toList();
  }
}
