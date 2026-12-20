package com.dtrps.modules.discovery.service;

import com.dtrps.modules.discovery.service.RecommendationCatalogue.Snapshot;
import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class RecommendationCatalogueFixture {
  static final Snapshot SEED = loadSeed();

  private RecommendationCatalogueFixture() {}

  private static Snapshot loadSeed() {
    try (var input = RecommendationCatalogueFixture.class
        .getResourceAsStream("/db/recommendation-config.sql")) {
      var sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      var rows = Pattern.compile("(?m)^ +\\('([^']+)', (?:'([^']+)', )?'(\\{.*})'\\)[,]?$").matcher(sql);
      var mapper = new ObjectMapper();
      Map<String, Map<String, RecommendationOptionConfig>> groups = new LinkedHashMap<>();
      var budget = new ArrayList<RecommendationOptionConfig>();
      while (rows.find()) {
        String group = rows.group(2) == null ? "EXPERIENCE" : rows.group(1);
        String code = rows.group(2) == null ? rows.group(1) : rows.group(2);
        var config = mapper.readValue(rows.group(3).replace("''", "'"), RecommendationOptionConfig.class);
        groups.computeIfAbsent(group, ignored -> new LinkedHashMap<>()).put(code.toLowerCase(Locale.ROOT), config);
        if ("BUDGET".equals(group)) budget.add(config);
      }
      return new Snapshot(groups, Map.of("localEatery", "Quán ăn địa phương", "park", "Công viên"), budget);
    } catch (Exception failure) {
      throw new IllegalStateException("Could not read seeded recommendation options", failure);
    }
  }
}
