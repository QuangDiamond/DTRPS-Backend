
package com.dtrps.modules.discovery.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.dto.TripRecommendationOptions;
import com.dtrps.modules.itinerary.repository.TravelPlanRepository;
import com.dtrps.modules.poi.entity.SpecialNeed;
import com.dtrps.modules.discovery.service.RecommendationCatalogue.Snapshot;
import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import com.dtrps.modules.user.repository.PreferenceRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanProfileResolver {

    private static final Pattern COMPANION_PATTERN =
        Pattern.compile(
            "Hình thức đồng hành\\s*:\\s*([^\\r\\n.;]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
        );

    private final TravelPlanRepository plans;
    private final PreferenceRepository preferences;
    private final RecommendationCatalogue catalogue;

    public PlanProfileResolver(
            TravelPlanRepository plans,
            PreferenceRepository preferences, RecommendationCatalogue catalogue) {
        this.plans = plans;
        this.preferences = preferences;
        this.catalogue = catalogue;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PlanProfile resolve(Long userId, Long planId) {

        TravelPlan plan = plans
            .findByPlanIdAndUserUserId(planId, userId)
            .orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND,
                "Không tìm thấy kế hoạch du lịch"
            ));

        Snapshot config = catalogue.read();
        var experienceCodes = plan.getExperiencePreferences() == null
            ? List.<String>of() : List.copyOf(plan.getExperiencePreferences());
        var codes = new LinkedHashSet<String>();
        if (plan.getCategoryCodes() != null) codes.addAll(plan.getCategoryCodes());
        config.get("EXPERIENCE", experienceCodes).stream()
            .flatMap(option -> option.categoryCodes().stream())
            .forEach(codes::add);

        // Keep explicit user selections alongside categories derived by the server.
        List<String> eligibleCodes = codes.stream()
            .filter(Objects::nonNull)
            .filter(config.categoryNames()::containsKey)
            .distinct()
            .toList();

        // Các mã lưu trú người dùng chủ động chọn: chỉ khi có mã này
        // thì địa điểm lưu trú tương ứng mới được đưa vào gợi ý.
        List<String> lodgingCodes = eligibleCodes.stream()
            .filter(config.lodgingCodes()::contains)
            .toList();

        List<String> names = eligibleCodes.stream()
            .map(config.categoryNames()::get)
            .toList();

        int days = (int) ChronoUnit.DAYS.between(
            plan.getStartDate(),
            plan.getEndDate()
        ) + 1;

        return new PlanProfile(
            plan.getPlanId(),
            plan.getDestination(),
            days,
            plan.getGroupSize(),
            plan.getBudget(),
            plan.getCurrency(),
            plan.getTravelPace(),
            eligibleCodes,
            names,
            parseCompanion(plan.getDescription()),
            lodgingCodes,
            // Câu trả lời cá nhân hóa (mục đích/phong cách/trải nghiệm/kỷ niệm) đã lưu trên plan.
            plan.getExperiencePreferences() == null
                ? List.of()
                : List.copyOf(plan.getExperiencePreferences()),
            // Yêu cầu đặc biệt nằm trong hồ sơ "Sở thích du lịch" của người dùng.
            preferences.findByUserUserId(userId)
                .map(p -> p.getSpecialNeeds().stream()
                    .map(SpecialNeed::getCode)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toUnmodifiableSet()))
                .orElse(Set.of()),
            plan.getRecommendationOptions(), config
        );
    }

    private String parseCompanion(String description) {
        if (description == null || description.isBlank()) {
            return "UNKNOWN";
        }

        Matcher matcher =
            COMPANION_PATTERN.matcher(description);

        if (!matcher.find()) {
            return "UNKNOWN";
        }

        return matcher.group(1).trim();
    }

    public record PlanProfile(
        Long planId,
        String destination,
        int days,
        int groupSize,
        BigDecimal totalBudget,
        String currency,
        String travelPace,
        List<String> categoryCodes,
        List<String> categoryNames,
        String companionType,
        List<String> lodgingCodes,
        List<String> experienceCodes,
        Set<String> specialNeeds,
        TripRecommendationOptions options,
        Snapshot catalogue
    ) {
        public PlanProfile(Long planId, String destination, int days, int groupSize, BigDecimal totalBudget,
                String currency, String travelPace, List<String> categoryCodes, List<String> categoryNames,
                String companionType, List<String> lodgingCodes, List<String> experienceCodes, Set<String> specialNeeds) {
            this(planId, destination, days, groupSize, totalBudget, currency, travelPace, categoryCodes,
                    categoryNames, companionType, lodgingCodes, experienceCodes, specialNeeds, null, Snapshot.EMPTY);
        }
        public PlanProfile(Long planId, String destination, int days, int groupSize, BigDecimal totalBudget,
                String currency, String travelPace, List<String> categoryCodes, List<String> categoryNames,
                String companionType, List<String> lodgingCodes, List<String> experienceCodes, Set<String> specialNeeds,
                TripRecommendationOptions options) {
            this(planId, destination, days, groupSize, totalBudget, currency, travelPace, categoryCodes,
                    categoryNames, companionType, lodgingCodes, experienceCodes, specialNeeds, options, Snapshot.EMPTY);
        }

        public RecommendationOptionConfig companionConfig() {
            var direct = catalogue.get("COMPANION", companionType);
            if (direct != null || companionType == null) return direct;
            String label = companionType.toLowerCase(java.util.Locale.ROOT);
            return catalogue.groups().getOrDefault("COMPANION", Map.of()).values().stream()
                .filter(option -> option.matchingKeywords().stream()
                    .anyMatch(keyword -> label.contains(keyword.toLowerCase(java.util.Locale.ROOT))))
                .findFirst().orElse(null);
        }

        public List<RecommendationOptionConfig> selectedConfigs() {
            var result = new java.util.ArrayList<>(catalogue.get("EXPERIENCE", experienceCodes));
            result.addAll(catalogue.get("SPECIAL_NEED", specialNeeds));
            var companion = companionConfig();
            if (companion != null) result.add(companion);
            return result;
        }

        public Set<String> excludedCategories() {
            return selectedConfigs().stream().flatMap(config -> config.excludedCategoryCodes().stream())
                .collect(Collectors.toUnmodifiableSet());
        }

        /** Cần tránh nơi phải leo trèo, đi bộ nhiều. */
        public boolean limitedMobility() {
            return selectedConfigs().stream().anyMatch(RecommendationOptionConfig::limitedMobility);
        }

        public BigDecimal budgetPerPerson() {
            if (totalBudget == null || groupSize <= 0) {
                return null;
            }

            return totalBudget.divide(
                BigDecimal.valueOf(groupSize),
                2,
                RoundingMode.HALF_UP
            );
        }
    }
}
