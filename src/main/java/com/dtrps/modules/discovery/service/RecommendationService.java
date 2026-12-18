
package com.dtrps.modules.discovery.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.discovery.repository
    .RecommendationCandidateRepository;
import com.dtrps.modules.discovery.repository
    .RecommendationCandidateRepository.Candidate;
import com.dtrps.modules.discovery.service
    .PlanProfileResolver.PlanProfile;
import com.dtrps.modules.discovery.service
    .PlaceScorer.ScoreBreakdown;
import com.dtrps.modules.discovery.service
    .PlaceScorer.ScoredCandidate;
import com.dtrps.modules.poi.entity.PlaceImage;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.poi.repository.PlaceReviewRepository;
import com.dtrps.modules.admin.service.SystemSettingsService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RecommendationService {
    private static final Map<String, List<String>> DINING_KEYWORDS = Map.of(
        "VEGETARIAN", List.of("món chay", "đồ chay", "thực đơn chay", "ăn chay", "thuần chay", "nhà hàng chay", "quán chay"),
        "LOCAL", List.of("ẩm thực địa phương", "món địa phương", "đặc sản", "món truyền thống",
            "phở bò", "bún chả", "mì quảng", "cơm tấm", "bánh xèo", "bún bò", "cao lầu"),
        "INTERNATIONAL", List.of("ẩm thực quốc tế", "món quốc tế", "món âu", "ẩm thực âu",
            "ẩm thực nhật", "ẩm thực hàn", "ẩm thực thái", "ẩm thực trung hoa",
            "món nhật", "món hàn", "món thái", "sushi", "ramen", "pasta", "pizza", "steak"),
        "SEAFOOD", List.of("hải sản", "seafood", "tôm hùm", "cua biển", "mực nướng", "hàu nướng"),
        "BUFFET", List.of("buffet", "ăn tự chọn"),
        "FAST_FOOD", List.of("đồ ăn nhanh", "thức ăn nhanh", "fast food", "burger", "gà rán", "pizza", "hot dog"),
        "PASTRIES", List.of("bánh ngọt", "bánh kem", "tiệm bánh", "tiệm patisserie",
            "patisserie", "pastry", "croissant", "macaron", "cheesecake", "cupcake"));

    private static final Pattern DINING_CLAUSE_BOUNDARY = Pattern.compile(
        "[.!?;:\\r\\n]+|(?U)\\s*(?:,?\\s*\\b(?:nhưng|tuy nhiên|but|however)\\b|,\\s*(?=(?:có|phục vụ|bán|cung cấp)\\b))\\s*"
    );
    private static final Pattern DINING_NEGATION = Pattern.compile(
        "(?U)\\b(?:(?:không|chẳng|chưa)\\s+(?:có|còn|phục vụ|bán|cung cấp|làm|nhận|tổ chức|chuyên)"
            + "|ngừng|dừng|hết|thiếu|no|not|without)\\b"
    );
    private static final Pattern DINING_AFFIRMATION = Pattern.compile(
        "(?U)\\b(?:vẫn|cũng có|có thêm|ngoài ra có)\\b"
    );
    private static final Map<String, Pattern> DINING_PATTERNS = DINING_KEYWORDS.entrySet().stream()
        .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, entry ->
            Pattern.compile("(?U)\\b(?:" + String.join("|", entry.getValue()) + ")\\b")));

    private static final Logger log =
        LoggerFactory.getLogger(RecommendationService.class);


    private final PlanProfileResolver profileResolver;
    private final PreferenceQueryBuilder queryBuilder;
    private final EmbeddingGateway embeddingGateway;
    private final RecommendationCandidateRepository candidates;
    private final PlaceScorer scorer;
    private final RecommendationExplainer explainer;
    private final PlaceImageRepository images;
    private final PlaceReviewRepository reviews;
    private final SystemSettingsService settings;

    public RecommendationService(
            PlanProfileResolver profileResolver,
            PreferenceQueryBuilder queryBuilder,
            EmbeddingGateway embeddingGateway,
            RecommendationCandidateRepository candidates,
            PlaceScorer scorer,
            RecommendationExplainer explainer,
            PlaceImageRepository images,
            PlaceReviewRepository reviews,
            SystemSettingsService settings) {

        this.profileResolver = profileResolver;
        this.queryBuilder = queryBuilder;
        this.embeddingGateway = embeddingGateway;
        this.candidates = candidates;
        this.scorer = scorer;
        this.explainer = explainer;
        this.images = images;
        this.reviews = reviews;
        this.settings = settings;
    }

    public RecommendationResponse recommend(
            Long userId,
            Long planId) {

        // 1. Kiểm tra quyền sở hữu và lấy Travel Plan.
        PlanProfile profile =
            profileResolver.resolve(userId, planId);

        if (profile.days() < 1 || profile.days() > 60) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "Chuyến đi cần từ 1 đến 60 ngày"
            );
        }

        // 2. Xác định số địa điểm cần thiết.
        int perDay = placesPerDay(profile.travelPace());

        int needed = profile.days() * perDay;

        String priority = profile.options() == null ? null : profile.options().priority();
        var weights = settings.recommendationSettings().weightsFor(priority);
        boolean degraded = false;
        List<String> warnings = new ArrayList<>();
        float[] queryVector = null;
        if (weights.semantic() > 0) {
            String queryText = queryBuilder.build(profile);
            try {
                queryVector = embeddingGateway.embed(queryText);
            } catch (ApiException ex) {
                degraded = true;
                log.warn("AI embedding unavailable for planId={}", planId);
                warnings.add(
                    "Dịch vụ AI tạm thời không khả dụng. "
                    + "Kết quả được xếp hạng theo các tiêu chí còn dữ liệu: loại hình, ngân sách và sao đánh giá.");
            }
        }
        List<Candidate> availableCandidates = findCandidates(userId, profile, queryVector);

        // 5. Loại Bar & Pub khi đi cùng trẻ nhỏ (yêu cầu đặc biệt "kids" hoặc hình thức "Gia đình").
        if (profile.withKids()) {
            availableCandidates = availableCandidates.stream()
                .filter(c -> !hasCategory(c, "barPub"))
                .toList();
        }

        if (profile.options() != null) {
            List<String> diningStyles = profile.options().selectedDiningStyles();
            availableCandidates = availableCandidates.stream()
                .filter(candidate -> matchesTripPreferences(candidate, profile, diningStyles))
                .toList();
        }
        int available = availableCandidates.size();

        // 6. Weighted Scoring.
        List<ScoredCandidate> scored = new ArrayList<>();

        Map<Long, Double> ratings = new HashMap<>();
        if (!availableCandidates.isEmpty() && weights.rating() > 0) {
            List<Long> reviewPlaceIds = availableCandidates.stream().map(Candidate::placeId).toList();
            for (Object[] row : reviews.ratingsFor(reviewPlaceIds)) {
                ratings.put((Long) row[0], ((Number) row[1]).doubleValue());
            }
        }

        for (Candidate candidate : availableCandidates) {
            scored.add(scorer.score(candidate, profile, weights, ratings.get(candidate.placeId())));
        }

        scored.sort(
            Comparator.comparingDouble(
                ScoredCandidate::score
            ).reversed().thenComparing(
                s -> s.candidate().placeId()
            )
        );

        // 7. Trả về toàn bộ địa điểm phù hợp (không cắt bớt), đã xếp giảm dần theo điểm.
        int recommendedCount = available;

// 8. Xếp thẳng theo điểm: phù hợp nhất đứng đầu, giảm dần.
        List<ScoredCandidate> ranked =
            scored.subList(0, recommendedCount);

        // 9. Lấy ảnh chính cho các địa điểm.
        List<Long> placeIds = ranked.stream()
            .map(s -> s.candidate().placeId())
            .toList();

        Map<Long, String> imageUrls = new HashMap<>();

        if (!placeIds.isEmpty()) {
            for (PlaceImage image :
                    images.findForPlaces(placeIds)) {

                imageUrls.putIfAbsent(
                    image.getPlace().getPlaceId(),
                    image.getImageUrl()
                );
            }
        }

        // 10. Chuyển thành response cho Frontend.
        List<RecommendedPlace> items = new ArrayList<>();

        for (int i = 0; i < ranked.size(); i++) {

            ScoredCandidate scoredPlace =
                ranked.get(i);

            Candidate candidate =
                scoredPlace.candidate();

            RecommendationExplainer.Explanation why =
                explainer.explain(scoredPlace, profile);

            items.add(new RecommendedPlace(
                i + 1,
                candidate.placeId(),
                candidate.name(),
                candidate.address(),
                candidate.primaryCategoryCode(),
                candidate.categoryCodes(),
                imageUrls.get(candidate.placeId()),
                candidate.priceType(),
                candidate.referencePrice(),
                candidate.latitude(),
                candidate.longitude(),
                scoredPlace.score(),
                scoredPlace.breakdown(),
                why.matchPercent(),
                why.matchLabel(),
                why.reasons(),
                why.cautions(),
                candidate.province(),
                candidate.categoryGroup()
            ));
        }

        // 11. Cảnh báo thiếu địa điểm.
        long sightseeingCount = profile.options() == null ? available : availableCandidates.stream()
            .filter(candidate -> !"fnb".equals(candidate.categoryGroup()) && !"lodging".equals(candidate.categoryGroup()))
            .count();
        if (sightseeingCount < needed) {
            warnings.add(
                "Chỉ có " + sightseeingCount
                + " địa điểm phù hợp điều kiện lọc, "
                + "trong khi kế hoạch cần khoảng "
                + needed + " địa điểm."
            );
        }

        return new RecommendationResponse(
            profile.planId(),
            needed,
            available,
            degraded,
            List.copyOf(items),
            List.copyOf(warnings)
        );
    }

    private List<Candidate> findCandidates(Long userId, PlanProfile profile, float[] queryVector) {
        if (profile.options() != null) {
            return candidates.findTripCandidates(
                profile.planId(), userId, profile.options().provinceCodes(), queryVector);
        }
        return queryVector == null
            ? candidates.findRuleOnlyCandidates(
                profile.planId(), userId, profile.destination(), profile.lodgingCodes())
            : candidates.findCandidates(
                profile.planId(), userId, profile.destination(), profile.lodgingCodes(), queryVector);
    }

    private boolean matchesTripPreferences(Candidate candidate, PlanProfile profile, List<String> diningStyles) {
        var options = profile.options();
        if ("lodging".equals(candidate.categoryGroup()) && !options.lodgingCodes().isEmpty()) {
            return options.lodgingCodes().stream().anyMatch(code -> hasCategory(candidate, code));
        }
        if ("fnb".equals(candidate.categoryGroup()) && !diningStyles.isEmpty()) {
            return diningStyles.stream()
                .anyMatch(style -> matchesDiningStyle(style, candidate.name(), candidate.description(),
                    "LOCAL".equals(style) && hasCategory(candidate, "localEatery")));
        }
        return true;
    }

    static boolean matchesDiningStyle(String style, String name, String description, boolean categoryMatch) {
        Pattern keywords = DINING_PATTERNS.get(style);
        if (keywords == null) return false;

        boolean denied = false;
        if (description != null) {
            for (String clause : DINING_CLAUSE_BOUNDARY.split(description.toLowerCase(Locale.ROOT))) {
                var matches = keywords.matcher(clause);
                while (matches.find()) {
                    String preceding = clause.substring(0, matches.start());
                    var negation = DINING_NEGATION.matcher(preceding);
                    int lastNegation = -1;
                    while (negation.find()) {
                        lastNegation = negation.end();
                    }
                    String following = clause.substring(matches.end()).stripLeading();
                    if (following.startsWith("không còn") || following.startsWith("đã ngừng")) {
                        denied = true;
                    } else if (lastNegation < 0
                            || DINING_AFFIRMATION.matcher(preceding.substring(lastNegation)).find()) {
                        return true;
                    } else {
                        denied = true;
                    }
                }
            }
        }
        return !denied && (categoryMatch
            || (name != null && keywords.matcher(name.toLowerCase(Locale.ROOT)).find()));
    }

    private int placesPerDay(String pace) {
        if (pace == null) {
            return 4;
        }

        return switch (pace.toUpperCase()) {
            case "RELAXED" -> 3;
            case "PACKED" -> 6;
            default -> 4;
        };
    }

    private boolean hasCategory(
            Candidate candidate,
            String categoryCode) {

        return candidate.categoryCodes() != null
            && candidate.categoryCodes().stream()
                .anyMatch(code ->
                    code != null
                    && code.equalsIgnoreCase(categoryCode)
                );
    }

    public record RecommendedPlace(
        int rank,
        Long placeId,
        String name,
        String address,
        String categoryCode,
        Set<String> categoryCodes,
        String imageUrl,
        String priceType,
        BigDecimal referencePrice,
        Double latitude,
        Double longitude,
        double score,
        ScoreBreakdown breakdown,
        /** Độ phù hợp 0–100 (= điểm × 100) để hiển thị. */
        int matchPercent,
        /** Rất phù hợp / Phù hợp / Có thể bạn thích. */
        String matchLabel,
        /** Lý do gợi ý (tối đa 4), dựa trên các thành phần chấm điểm và mô tả địa điểm. */
        List<String> reasons,
        /** Lưu ý (chi phí cao, phải leo trèo…); rỗng nếu không có. */
        List<String> cautions,
        String province,
        String categoryGroup
    ) {}

    public record RecommendationResponse(
        Long planId,
        int needed,
        int available,
        boolean degraded,
        List<RecommendedPlace> items,
        List<String> warnings
    ) {}
}
