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
    @Pattern(regexp = "ANY|VEGETARIAN") String dining,
    @Size(max = 20) List<@NotBlank @Size(max = 50) String> lodgingCodes,
    @Pattern(regexp = "DEFAULT|PLACE|BUDGET") String priority,
    @Size(min = 1, max = 3) List<@NotBlank @Pattern(regexp = "walk|car|motorbike") String> transports) {

  public TripRecommendationOptions(List<String> provinceCodes, String transport, String dining,
      List<String> lodgingCodes, String priority) {
    this(provinceCodes, transport, dining, lodgingCodes, priority, null);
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
