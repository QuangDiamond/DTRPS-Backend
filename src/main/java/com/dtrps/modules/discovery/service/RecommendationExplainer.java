package com.dtrps.modules.discovery.service;

import com.dtrps.modules.discovery.repository.RecommendationCandidateRepository.Candidate;
import com.dtrps.modules.discovery.service.PlaceScorer.ScoredCandidate;
import com.dtrps.modules.discovery.service.PlanProfileResolver.PlanProfile;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Giải thích vì sao một địa điểm được gợi ý: độ phù hợp (%) + các lý do + lưu ý.
 *
 * <p>Dựa trên luật, không gọi AI: lý do lấy từ chính các thành phần đã dùng để chấm điểm (khớp loại
 * hình, ngân sách, yêu cầu đặc biệt) và đối chiếu câu trả lời cá nhân hóa / hình thức đồng hành với mô
 * tả địa điểm – vốn được viết bằng cùng bộ từ vựng của form (hợp cặp đôi, yên tĩnh, thiên nhiên…).
 */
@Component
public class RecommendationExplainer {

    private static final int MAX_REASONS = 4;

    public record Explanation(int matchPercent, String matchLabel, List<String> reasons, List<String> cautions) {}

    public Explanation explain(ScoredCandidate scored, PlanProfile profile) {
        Candidate place = scored.candidate();
        String text = place.description() == null ? "" : place.description().toLowerCase(Locale.ROOT);
        Set<String> reasons = new LinkedHashSet<>();
        List<String> cautions = new ArrayList<>();

        // 1. Đúng loại hình người dùng thích.
        List<String> matched = new ArrayList<>();
        List<String> codes = profile.categoryCodes();
        List<String> names = profile.categoryNames();
        for (int i = 0; i < codes.size() && i < names.size(); i++) {
            String code = codes.get(i);
            if (place.categoryCodes().stream().anyMatch(c -> c.equalsIgnoreCase(code))) {
                matched.add(names.get(i));
            }
        }
        if (!matched.isEmpty()) {
            reasons.add("Đúng loại hình bạn thích: " + String.join(", ", matched));
        }

        var options = new ArrayList<>(profile.selectedConfigs());
        var pace = profile.catalogue().get("PACE", profile.travelPace());
        if (pace != null) options.add(pace);
        if (profile.options() != null) {
            options.addAll(profile.catalogue().get("TRANSPORT", profile.options().selectedTransports()));
            if ("fnb".equals(place.categoryGroup())) {
                options.addAll(profile.catalogue().get("DINING_STYLE", profile.options().selectedDiningStyles()));
            }
        }
        for (var option : options) {
            boolean matches = RecommendationService.matchesDiningStyle(
                profile.catalogue().patterns().get(option), place.name(), text,
                option.categoryCodes().stream().filter(profile.catalogue().categoryNames()::containsKey)
                    .anyMatch(place.categoryCodes()::contains));
            if (matches && option.recommendationReason() != null) reasons.add(option.recommendationReason());
            if (option.recommendationCaution() != null
                && (option.limitedMobility() ? place.strenuous() : matches)
                && !cautions.contains(option.recommendationCaution())) {
                cautions.add(option.recommendationCaution());
            }
        }

        // 4. Chi phí so với ngân sách.
        String costReason = costReason(place, scored.breakdown().budgetScore(), cautions);
        if (costReason != null) {
            reasons.add(costReason);
        }

        // Không có lý do cụ thể: dựa vào độ gần ngữ nghĩa.
        Double semantic = scored.breakdown().semanticScore();
        if (reasons.isEmpty()) {
            reasons.add(semantic != null && semantic >= 0.6
                ? "Mô tả địa điểm rất gần với mong muốn của bạn"
                : "Điểm tham quan nổi bật tại " + profile.destination());
        }

        int percent = (int) Math.round(Math.max(0, Math.min(1, scored.score())) * 100);
        String label = percent >= 75 ? "Rất phù hợp" : percent >= 55 ? "Phù hợp" : "Có thể bạn thích";
        return new Explanation(percent, label, reasons.stream().limit(MAX_REASONS).toList(), List.copyOf(cautions));
    }

    private static String costReason(Candidate place, double budgetScore, List<String> cautions) {
        BigDecimal price = place.referencePrice();
        if (price == null || place.priceType() == null) return null;
        if (price.signum() == 0) return "Miễn phí tham quan";

        String unit = switch (place.priceType().toUpperCase(Locale.ROOT)) {
            case "ROOM_NIGHT" -> "/đêm";
            case "AVG_MEAL" -> "/người/bữa";
            case "AVG_DRINK" -> "/đồ uống";
            default -> "/người";
        };
        String amount = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(price) + " ₫" + unit;
        if (budgetScore >= 0.85) return "Chi phí thấp so với ngân sách của bạn (khoảng " + amount + ")";
        if (budgetScore < 0.5) cautions.add("Chi phí khá cao so với ngân sách mỗi ngày (khoảng " + amount + ").");
        return null;
    }
}
