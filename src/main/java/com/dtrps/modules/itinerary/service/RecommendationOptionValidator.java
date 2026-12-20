package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import com.dtrps.modules.itinerary.repository.FormOptionRepository;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.repository.PlaceCategoryRepository;
import java.util.LinkedHashSet;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class RecommendationOptionValidator {
  private final PlaceCategoryRepository categories;
  private final FormOptionRepository forms;

  public RecommendationOptionValidator(PlaceCategoryRepository categories, FormOptionRepository forms) {
    this.categories = categories;
    this.forms = forms;
  }

  public void validate(String group, RecommendationOptionConfig config) {
    if (config == null || config.semanticPhrase() == null) {
      throw invalid("Hãy nhập cụm từ ngữ nghĩa dùng để gợi ý.");
    }
    if ("PACE".equals(group) && config.placesPerDay() == null) {
      throw invalid("Hãy nhập số địa điểm dự kiến mỗi ngày.");
    }
    if ("DINING_STYLE".equals(group) && config.matchingKeywords().isEmpty()
        && config.categoryCodes().isEmpty()) {
      throw invalid("Hãy nhập từ khóa hoặc chọn danh mục ăn uống.");
    }
    if (config.defaultDiningStyle() != null && (!"SPECIAL_NEED".equals(group)
        || forms.findByGroup_GroupCodeAndActiveTrueOrderBySortOrderAsc("DINING_STYLE").stream()
            .noneMatch(option -> config.defaultDiningStyle().equals(option.getOptionCode())
                && option.getRecommendationConfig() != null))) {
      throw invalid("Hãy chọn một phong cách ăn uống đang hoạt động và có cấu hình gợi ý.");
    }
    var codes = new LinkedHashSet<>(config.categoryCodes());
    codes.addAll(config.excludedCategoryCodes());
    if (codes.isEmpty()) return;
    var selected = categories.findByCodeIn(codes);
    if (selected.size() != codes.size() || selected.stream().anyMatch(c -> !isActive(c))) {
      throw invalid("Danh mục địa điểm phải tồn tại và đang hoạt động.");
    }
    if ("DINING_STYLE".equals(group) && selected.stream()
        .filter(c -> config.categoryCodes().contains(c.getCode()))
        .anyMatch(c -> c.getParent() == null || !"fnb".equals(c.getParent().getCode()))) {
      throw invalid("Phong cách ăn uống chỉ được ánh xạ đến danh mục con của nhóm ăn uống.");
    }
  }

  private static boolean isActive(PlaceCategory category) {
    return "ACTIVE".equals(category.getStatus())
        && (category.getParent() == null || "ACTIVE".equals(category.getParent().getStatus()));
  }

  private static ApiException invalid(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, message);
  }
}
