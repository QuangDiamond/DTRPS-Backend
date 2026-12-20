package com.dtrps.modules.discovery.service;

import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import com.dtrps.modules.itinerary.repository.FormOptionRepository;
import com.dtrps.modules.itinerary.repository.PreferenceQuestionOptionRepository;
import com.dtrps.modules.poi.repository.PlaceCategoryRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class RecommendationCatalogue {
  private final FormOptionRepository forms;
  private final PreferenceQuestionOptionRepository questions;
  private final PlaceCategoryRepository categories;

  public RecommendationCatalogue(FormOptionRepository forms,
      PreferenceQuestionOptionRepository questions, PlaceCategoryRepository categories) {
    this.forms = forms;
    this.questions = questions;
    this.categories = categories;
  }

  /** Read one committed version per request, including metadata referenced by historic plans. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Snapshot read() {
    Map<String, Map<String, RecommendationOptionConfig>> groups = new LinkedHashMap<>();
    List<RecommendationOptionConfig> budget = new ArrayList<>();
    for (var option : forms.findAllByOrderBySortOrderAscOptionIdAsc()) {
      String group = option.getGroup().getGroupCode();
      var config = option.getRecommendationConfig();
      if (config == null) continue;
      if ("BUDGET".equals(group)) {
        if (option.isActive()) budget.add(config);
      } else {
        if ("SPECIAL_NEED".equals(group) && !option.isActive()) continue;
        groups.computeIfAbsent(group, key -> new LinkedHashMap<>()).put(key(option.getOptionCode()), config);
      }
    }
    Map<String, RecommendationOptionConfig> experiences = new LinkedHashMap<>();
    for (var answer : questions.findAllByOrderByOptionIdAsc()) {
      if (answer.getRecommendationConfig() != null) {
        experiences.putIfAbsent(key(answer.getCode()), answer.getRecommendationConfig());
      }
    }
    groups.put("EXPERIENCE", experiences);
    Map<String, String> categoryNames = new LinkedHashMap<>();
    var lodging = new java.util.HashSet<String>();
    var active = categories.findByStatusOrderByCategoryIdAsc("ACTIVE");
    var activeIds = active.stream().map(c -> c.getCategoryId()).collect(java.util.stream.Collectors.toSet());
    var lodgingIds = active.stream().filter(c -> "lodging".equals(c.getCode()))
        .map(c -> c.getCategoryId()).collect(java.util.stream.Collectors.toSet());
    for (var category : active) {
      Long parentId = category.getParent() == null ? null : category.getParent().getCategoryId();
      if (parentId == null || activeIds.contains(parentId)) {
        categoryNames.put(category.getCode(), category.getName());
      }
      if (lodgingIds.contains(category.getCategoryId()) || lodgingIds.contains(parentId)) {
        lodging.add(category.getCode());
      }
    }
    return new Snapshot(groups, categoryNames, budget, lodging);
  }

  private static String key(String code) {
    return code == null ? "" : code.strip().toLowerCase(Locale.ROOT);
  }

  public record Snapshot(
      Map<String, Map<String, RecommendationOptionConfig>> groups,
      Map<String, String> categoryNames,
      List<RecommendationOptionConfig> budgetBands,
      Set<String> lodgingCodes,
      Map<RecommendationOptionConfig, Pattern> patterns) {
    public Snapshot(Map<String, Map<String, RecommendationOptionConfig>> groups,
        Map<String, String> categoryNames, List<RecommendationOptionConfig> budgetBands) {
      this(groups, categoryNames, budgetBands, Set.of());
    }

    public Snapshot(Map<String, Map<String, RecommendationOptionConfig>> groups,
        Map<String, String> categoryNames, List<RecommendationOptionConfig> budgetBands,
        Set<String> lodgingCodes) {
      this(groups, Map.copyOf(categoryNames), List.copyOf(budgetBands), Set.copyOf(lodgingCodes), compilePatterns(groups));
    }

    private static Map<RecommendationOptionConfig, Pattern> compilePatterns(
        Map<String, Map<String, RecommendationOptionConfig>> groups) {
      Map<RecommendationOptionConfig, Pattern> result = new LinkedHashMap<>();
      groups.values().stream().flatMap(group -> group.values().stream())
          .filter(option -> !option.matchingKeywords().isEmpty()).distinct()
          .forEach(option -> result.put(option, RecommendationService.diningPattern(option.matchingKeywords())));
      return Map.copyOf(result);
    }

    public static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), List.of());

    public RecommendationOptionConfig get(String group, String code) {
      return groups.getOrDefault(group, Map.of()).get(key(code));
    }

    public List<RecommendationOptionConfig> get(String group, Iterable<String> codes) {
      List<RecommendationOptionConfig> options = new ArrayList<>();
      for (String code : codes) {
        var option = get(group, code);
        if (option != null) options.add(option);
      }
      return options;
    }
  }
}
