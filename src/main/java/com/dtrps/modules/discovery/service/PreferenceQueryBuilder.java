package com.dtrps.modules.discovery.service;

import com.dtrps.modules.discovery.service.PlanProfileResolver.PlanProfile;
import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public class PreferenceQueryBuilder {
    public String build(PlanProfile profile) {
        StringBuilder text = new StringBuilder("Tôi muốn khám phá những địa điểm du lịch có trải nghiệm phù hợp với sở thích của mình.");
        var config = profile.catalogue();
        append(text, "Các loại trải nghiệm yêu thích", profile.categoryNames());
        append(text, "Tôi mong muốn", phrases(config.get("EXPERIENCE", profile.experienceCodes())));
        var companion = profile.companionConfig();
        if (companion != null) append(text, "Hình thức đồng hành", phrases(List.of(companion)));
        var needs = config.get("SPECIAL_NEED", profile.specialNeeds());
        if (profile.options() != null && (profile.options().diningStyles() != null || profile.options().dining() != null)) {
            needs = needs.stream().filter(option -> option.defaultDiningStyle() == null).toList();
        }
        append(text, "Yêu cầu đặc biệt", phrases(needs));

        BigDecimal budget = profile.budgetPerPerson();
        if ("VND".equalsIgnoreCase(profile.currency()) && budget != null && budget.signum() > 0) {
            config.budgetBands().stream()
                .filter(option -> option.semanticPhrase() != null)
                .filter(option -> option.budgetUpperBound() == null
                    || budget.compareTo(option.budgetUpperBound()) <= 0)
                .min(Comparator.comparing(RecommendationOptionConfig::budgetUpperBound,
                    Comparator.nullsLast(Comparator.naturalOrder())))
                .ifPresent(option -> append(text, "Ngân sách", phrases(List.of(option))));
        }

        if (profile.options() != null) {
            append(text, "Phương tiện", phrases(config.get("TRANSPORT", profile.options().selectedTransports())));
            append(text, "Ăn uống", phrases(config.get("DINING_STYLE", profile.options().selectedDiningStyles())));
        }
        var pace = config.get("PACE", profile.travelPace());
        if (pace != null) append(text, "Nhịp độ", phrases(List.of(pace)));
        return text.toString();
    }

    private static List<String> phrases(List<RecommendationOptionConfig> options) {
        return options.stream().map(RecommendationOptionConfig::semanticPhrase)
            .filter(Objects::nonNull).distinct().toList();
    }

    private static void append(StringBuilder text, String label, List<String> values) {
        if (!values.isEmpty()) text.append(' ').append(label).append(": ")
            .append(String.join("; ", values)).append('.');
    }
}
