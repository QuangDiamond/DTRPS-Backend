
package com.dtrps.modules.discovery.repository;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RecommendationCandidateRepository {

    private static final int DIMENSIONS = 1536;

    private final NamedParameterJdbcTemplate jdbc;

    public RecommendationCandidateRepository(
            NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String BASE_SQL = """
        SELECT
            p.place_id,
            p.name,
            p.address,
            p.description,
            province.name AS province_name,
            COALESCE(main_parent.code, main_cat.code) AS category_group,
            p.latitude,
            p.longitude,
            main_cat.code AS primary_category_code,

            ARRAY(
                SELECT x.code
                FROM (
                    SELECT c.code
                    FROM place_categories c
                    WHERE c.category_id = p.category_id

                    UNION

                    SELECT c.code
                    FROM place_category_links pcl
                    JOIN place_categories c
                      ON c.category_id = pcl.category_id
                    WHERE pcl.place_id = p.place_id
                ) x
                ORDER BY x.code
            ) AS category_codes,

            price.price_type,
            price.amount AS reference_price,

            -- Nơi phải leo trèo / vận động mạnh (dựa trên mô tả), dùng cho người lớn tuổi, hạn chế vận động.
            COALESCE(p.description, '') ~* '(leo núi|leo dốc|leo bậc|leo lên|leo khoảng|trekking|mạo hiểm|vượt thác|đu dây|leo bộ|bậc đá)'
                AS strenuous,

            %s AS cosine_similarity

        FROM places p

        JOIN provinces province
          ON province.province_id = p.province_id

       
LEFT JOIN place_categories main_cat
  ON main_cat.category_id = p.category_id

LEFT JOIN place_categories main_parent
  ON main_parent.category_id = main_cat.parent_id


        %s place_embeddings e
          ON e.place_id = p.place_id

        LEFT JOIN LATERAL (
            SELECT pp.price_type, pp.amount
            FROM place_prices pp
            WHERE pp.place_id = p.place_id
              AND pp.currency = 'VND'
            ORDER BY pp.amount ASC, pp.price_id ASC
            LIMIT 1
        ) price ON TRUE

        WHERE p.status = 'ACTIVE'

          AND (
              LOWER(TRIM(province.name)) IN (:destinations)
              OR LOWER(TRIM(province.code)) IN (:destinations)
          )

          AND NOT EXISTS (
              SELECT 1
              FROM plan_places selected
              WHERE selected.place_id = p.place_id
                AND selected.plan_id = :planId
          )

          AND NOT EXISTS (
              SELECT 1
              FROM itinerary_items item
              JOIN itinerary_days day
                ON day.day_id = item.day_id
              JOIN itineraries itinerary
                ON itinerary.itinerary_id = day.itinerary_id
              WHERE itinerary.plan_id = :planId
                AND itinerary.status IN ('DRAFT', 'ACTIVE')
                AND item.place_id = p.place_id
                AND item.status NOT IN ('CANCELLED', 'SKIPPED')
          )

         
AND p.category_id IS NOT NULL

AND (
    COALESCE(main_parent.code, main_cat.code) <> 'lodging'
    %s
    %s
)

        ORDER BY %s
        """;

    // Điểm lưu trú chỉ được gợi ý khi khớp loại hình lưu trú
    // mà người dùng đã chọn (hoặc chọn cả nhóm "lodging").
    private static final String LODGING_ALLOWED = """
        OR main_cat.code IN (:lodgingCodes)
        OR main_parent.code IN (:lodgingCodes)
        OR EXISTS (
            SELECT 1
            FROM place_category_links lodging_link
            JOIN place_categories lodging_cat
              ON lodging_cat.category_id = lodging_link.category_id
            WHERE lodging_link.place_id = p.place_id
              AND lodging_cat.code IN (:lodgingCodes)
        )
        """;

    // Địa điểm người dùng đã lưu Yêu thích tại tỉnh đến luôn được giữ lại để chấm % phù hợp.
    private static final String FAVORITE_ALLOWED = """
        OR EXISTS (
            SELECT 1
            FROM favorites fav
            WHERE fav.user_id = :userId
              AND fav.place_id = p.place_id
        )
        """;

    public List<Candidate> findCandidates(
            Long planId,
            String destination,
            Collection<String> lodgingCodes,
            float[] queryVector) {
        return findCandidates(planId, null, destination, lodgingCodes, queryVector);
    }

    public List<Candidate> findCandidates(
            Long planId,
            Long userId,
            String destination,
            Collection<String> lodgingCodes,
            float[] queryVector) {
        return query(planId, userId, List.of(destination), lodgingCodes, queryVector, false);
    }

    public List<Candidate> findRuleOnlyCandidates(
            Long planId,
            String destination,
            Collection<String> lodgingCodes) {
        return findRuleOnlyCandidates(planId, null, destination, lodgingCodes);
    }

    public List<Candidate> findRuleOnlyCandidates(
            Long planId,
            Long userId,
            String destination,
            Collection<String> lodgingCodes) {
        return query(planId, userId, List.of(destination), lodgingCodes, null, false);
    }

    public List<Candidate> findTripCandidates(
            Long planId, Long userId, List<String> provinces, float[] queryVector) {
        return query(planId, userId, provinces, List.of("lodging"), queryVector, true);
    }

    private List<Candidate> query(
            Long planId,
            Long userId,
            List<String> destinations,
            Collection<String> lodgingCodes,
            float[] queryVector,
            boolean includePlacesWithoutVector) {

        if (planId == null
                || destinations == null
                || destinations.isEmpty()) {
            throw new IllegalArgumentException(
                "PlanId và destination không hợp lệ"
            );
        }

        boolean hasVector = queryVector != null;

        String similarityExpression = hasVector
            ? "1.0 - (e.embedding <=> CAST(:queryVector AS vector))"
            : "NULL::double precision";

        String embeddingJoin = hasVector && !includePlacesWithoutVector ? "JOIN" : "LEFT JOIN";

        String orderExpression = hasVector
            ? "e.embedding <=> CAST(:queryVector AS vector), p.place_id"
            : "p.place_id";

        boolean hasLodging =
            lodgingCodes != null && !lodgingCodes.isEmpty();

        boolean hasUser = userId != null;

        String sql = BASE_SQL.formatted(
            similarityExpression,
            embeddingJoin,
            hasLodging ? LODGING_ALLOWED : "",
            hasUser ? FAVORITE_ALLOWED : "",
            orderExpression
        );

        MapSqlParameterSource params =
            new MapSqlParameterSource()
                .addValue("planId", planId)
                .addValue(
                    "destinations",
                    destinations.stream().map(value -> value.trim().toLowerCase(Locale.ROOT)).toList()
                );

        if (hasUser) {
            params.addValue("userId", userId);
        }

        if (hasLodging) {
            params.addValue("lodgingCodes", List.copyOf(lodgingCodes));
        }

        if (hasVector) {
            params.addValue(
                "queryVector",
                toVectorLiteral(queryVector)
            );
        }

        return jdbc.query(sql, params, (rs, rowNum) ->
            mapCandidate(rs)
        );
    }

    private Candidate mapCandidate(ResultSet rs)
            throws SQLException {

        Array sqlArray = rs.getArray("category_codes");

        Set<String> categoryCodes = new LinkedHashSet<>();

        if (sqlArray != null) {
            String[] codes = (String[]) sqlArray.getArray();
            categoryCodes.addAll(Arrays.asList(codes));
        }

        return new Candidate(
            rs.getLong("place_id"),
            rs.getString("name"),
            rs.getString("address"),
            rs.getString("primary_category_code"),
            Collections.unmodifiableSet(categoryCodes),
            rs.getString("price_type"),
            rs.getBigDecimal("reference_price"),
            (Double) rs.getObject("latitude"),
            (Double) rs.getObject("longitude"),
            (Double) rs.getObject("cosine_similarity"),
            rs.getBoolean("strenuous"),
            rs.getString("description"),
            rs.getString("province_name"),
            rs.getString("category_group")
        );
    }

    private String toVectorLiteral(float[] vector) {

        if (vector.length != DIMENSIONS) {
            throw new IllegalArgumentException(
                "Vector phải có 1536 chiều"
            );
        }

        StringBuilder result = new StringBuilder("[");

        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException(
                    "Vector chứa giá trị không hợp lệ"
                );
            }

            if (i > 0) {
                result.append(",");
            }

            result.append(vector[i]);
        }

        return result.append("]").toString();
    }

    public record Candidate(
        Long placeId,
        String name,
        String address,
        String primaryCategoryCode,
        Set<String> categoryCodes,
        String priceType,
        BigDecimal referencePrice,
        Double latitude,
        Double longitude,
        Double cosineSimilarity,
        boolean strenuous,
        /** Mô tả địa điểm – dùng để giải thích lý do gợi ý (không trả ra API). */
        String description,
        String province,
        String categoryGroup
    ) {
        public Candidate(Long placeId, String name, String address, String primaryCategoryCode,
                Set<String> categoryCodes, String priceType, BigDecimal referencePrice, Double latitude,
                Double longitude, Double cosineSimilarity, boolean strenuous, String description) {
            this(placeId, name, address, primaryCategoryCode, categoryCodes, priceType, referencePrice,
                    latitude, longitude, cosineSimilarity, strenuous, description, null, null);
        }
    }
}
