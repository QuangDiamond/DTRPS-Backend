package com.dtrps.modules.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;

public record TripRecommendationOptions(
    @NotEmpty @Size(max = 34) List<@NotBlank @Size(max = 50) String> provinceCodes,
    @Pattern(regexp = "[a-zA-Z0-9_]{1,50}") String transport,
    // Dining style codes are admin-managed (FormOptionService, group "DINING_STYLE"), so they
    // can't be a compile-time @Pattern; checked instead in TravelPlanService.applyRecommendationOptions.
    String dining,
    @Size(max = 20) List<@NotBlank @Size(max = 50) String> lodgingCodes,
    @Pattern(regexp = "DEFAULT|PLACE|BUDGET") String priority,
    // Transport codes are admin-managed (FormOptionService, group "TRANSPORT"), so they can't be
    // a compile-time @Pattern either; checked in TravelPlanService.applyRecommendationOptions.
    @Size(min = 1, max = 50) List<@NotBlank @Size(max = 50) String> transports,
    @Size(max = 50) List<@NotBlank @Size(max = 50) String> diningStyles) {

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
