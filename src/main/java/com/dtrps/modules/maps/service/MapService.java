package com.dtrps.modules.maps.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.maps.dto.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

@Service
public class MapService {

    private static final String AUTO = "/Place/AutoComplete";
    private static final String DETAIL = "/Place/Detail";
    private static final String REVERSE = "/Geocode";
    private static final String DIRECTION = "/Direction";

    private static final int NEARBY_LIMIT = 5;

    private static final Set<String> VEHICLES = Set.of(
            "car",
            "bike",
            "taxi",
            "truck",
            "hd"
    );

    private static final Set<String> LIMITS = Set.of(
            "OVER_RATE_LIMIT",
            "OVER_QUERY_LIMIT",
            "OVER_DAILY_LIMIT",
            "RESOURCE_EXHAUSTED",
            "TOO_MANY_REQUESTS",
            "429"
    );

    private record RouteKey(
            String origin,
            String destination,
            String vehicle
    ) {}

    private final GoongGateway goong;

    private final Cache<RouteKey, RouteResponse> routes;

    private final Cache<String, GeoLocation> places;

    private final Cache<String, GeoLocation> addresses;

    private final Cache<Map<String, String>, List<AddressSuggestion>> suggestions;

    private final Cache<String, Boolean> rateLimits;

    private final Cache<String, Boolean> gatewayErrors;

    @Autowired
    public MapService(GoongGateway goong) {
        this(goong, Ticker.systemTicker());
    }

    MapService(GoongGateway goong, Ticker clock) {
        this.goong = goong;

        // Cache tối đa 256 tuyến đường trong 60 giây.
        routes = cache(clock, 256, 60);

        // Cache tối đa 2.000 địa điểm trong 10 phút.
        places = cache(clock, 2000, 600);

        // Cache địa chỉ theo tọa độ trong 60 giây.
        addresses = cache(clock, 512, 60);

        // Cache kết quả tìm kiếm trong 30 giây.
        suggestions = cache(clock, 512, 30);

        // Tạm dừng endpoint bị giới hạn trong 30 giây.
        rateLimits = cache(clock, 4, 30);

        // Tạm dừng endpoint gặp lỗi gateway trong 5 giây.
        gatewayErrors = cache(clock, 4, 5);
    }

    private static <K, V> Cache<K, V> cache(
            Ticker clock,
            int size,
            int seconds) {

        return Caffeine.newBuilder()
                .ticker(clock)
                .maximumSize(size)
                .expireAfterWrite(Duration.ofSeconds(seconds))
                .build();
    }

    // =========================================================
    // 1. TÌM KIẾM ĐỊA CHỈ
    // =========================================================

    public List<AddressSuggestion> autocomplete(
            String input,
            Double latitude,
            Double longitude) {

        Map<String, String> params = new HashMap<>();

        params.put("input", keyword(input));
        params.put("limit", "6");

        if (latitude != null && longitude != null) {
            params.put(
                    "location",
                    point(latitude, longitude)
            );
        }

        return suggestions.get(
                Map.copyOf(params),
                this::loadSuggestions
        );
    }

    private List<AddressSuggestion> loadSuggestions(
            Map<String, String> params) {

        JsonNode body = request(AUTO, params);

        JsonNode predictions = body.path("predictions");

        if (!predictions.isArray()) {
            if (noResults(body)) {
                return List.of();
            }

            throw unavailable();
        }

        int limit = Integer.parseInt(params.get("limit"));

        Set<String> ids = new HashSet<>();

        List<AddressSuggestion> result = new ArrayList<>();

        for (JsonNode p : predictions) {
            String id = p.path("place_id")
                    .asText("")
                    .trim();

            // Loại bỏ địa điểm thiếu ID hoặc trùng ID.
            if (id.isEmpty() || !ids.add(id)) {
                continue;
            }

            JsonNode format = p.path("structured_formatting");

            String description = p.path("description")
                    .asText("");

            result.add(
                    new AddressSuggestion(
                            id,
                            format.path("main_text")
                                    .asText(description),
                            format.path("secondary_text")
                                    .asText(""),
                            description
                    )
            );

            if (result.size() == limit) {
                break;
            }
        }

        return List.copyOf(result);
    }

    // =========================================================
    // 2. LẤY CHI TIẾT ĐỊA ĐIỂM
    // =========================================================

    public GeoLocation place(String placeId) {
        if (placeId == null || placeId.isBlank()) {
            throw new ApiException(
                    BAD_REQUEST,
                    "Mã địa điểm không hợp lệ"
            );
        }

        return places.get(placeId.trim(), id -> {
            JsonNode result = request(
                    DETAIL,
                    Map.of("place_id", id)
            ).path("result");

            JsonNode location = result
                    .path("geometry")
                    .path("location");

            if (!validLocation(location)) {
                throw new ApiException(
                        NOT_FOUND,
                        "Không tìm thấy địa điểm trên bản đồ"
                );
            }

            return locationOf(
                    result,
                    id,
                    location.path("lat").asDouble(),
                    location.path("lng").asDouble()
            );
        });
    }

    // =========================================================
    // 3. CHUYỂN TỌA ĐỘ THÀNH ĐỊA CHỈ
    // =========================================================

    public GeoLocation reverse(
            double latitude,
            double longitude) {

        return addresses.get(
                point(latitude, longitude),
                key -> {
                    JsonNode results = request(
                            REVERSE,
                            Map.of("latlng", key)
                    ).path("results");

                    if (!results.isArray()
                            || !results.path(0).isObject()) {
                        throw new ApiException(
                                NOT_FOUND,
                                "Không tìm thấy địa chỉ cho vị trí này"
                        );
                    }

                    // Giữ đúng tọa độ người dùng chọn trên bản đồ.
                    return locationOf(
                            results.get(0),
                            null,
                            latitude,
                            longitude
                    );
                }
        );
    }

    // =========================================================
    // 4. TÌM TIỆN ÍCH GẦN VỊ TRÍ HIỆN TẠI
    // =========================================================

    public List<NearbyPlace> nearby(
            double latitude,
            double longitude,
            String keyword,
            int radiusKm) {

        if (radiusKm < 1 || radiusKm > 30) {
            throw new ApiException(
                    BAD_REQUEST,
                    "Bán kính phải từ 1 đến 30 km"
            );
        }

        var params = Map.of(
                "input", keyword(keyword),
                "location", point(latitude, longitude),
                "radius", String.valueOf(radiusKm),
                "limit", String.valueOf(NEARBY_LIMIT),
                "more_compound", "true"
        );

        List<NearbyPlace> result = new ArrayList<>();

        // Tối đa 5 mã địa điểm khác nhau.
        // Giới hạn cả khi có điểm quá xa hoặc thiếu dữ liệu.
        for (var suggestion : suggestions.get(
                params,
                this::loadSuggestions
        )) {
            try {
                GeoLocation detail = place(
                        suggestion.placeId()
                );

                long meters = Math.round(
                        GeoDistance.meters(
                                latitude,
                                longitude,
                                detail.latitude(),
                                detail.longitude()
                        )
                );

                // Giữ biên độ bán kính như code cũ.
                if (meters > radiusKm * 1500L) {
                    continue;
                }

                String name = detail.name().isBlank()
                        ? suggestion.title()
                        : detail.name();

                result.add(
                        new NearbyPlace(
                                suggestion.placeId(),
                                name,
                                detail.address(),
                                detail.latitude(),
                                detail.longitude(),
                                meters
                        )
                );

            } catch (ApiException e) {

                // Một địa điểm không tồn tại thì tiếp tục tìm điểm khác.
                if (e.getStatus() == NOT_FOUND) {
                    continue;
                }

                // Không có kết quả nào thì trả lỗi cho Frontend.
                if (result.isEmpty()) {
                    throw e;
                }

                // Giữ những kết quả hợp lệ đã lấy được.
                // Dừng gọi thêm khi dịch vụ gặp lỗi.
                break;
            }
        }

        result.sort(
                Comparator.comparingLong(
                        NearbyPlace::distanceMeters
                )
        );

        return List.copyOf(result);
    }

    // =========================================================
    // 5. TÍNH TUYẾN ĐƯỜNG
    // =========================================================

    public RouteResponse directions(
            double fromLatitude,
            double fromLongitude,
            double toLatitude,
            double toLongitude,
            String vehicle) {

        String mode = vehicle == null || vehicle.isBlank()
                ? "car"
                : vehicle.trim().toLowerCase(Locale.ROOT);

        if (!VEHICLES.contains(mode)) {
            throw new ApiException(
                    BAD_REQUEST,
                    "Phương tiện phải là car, bike, taxi, truck hoặc hd"
            );
        }

        String from = point(
                fromLatitude,
                fromLongitude
        );

        String to = point(
                toLatitude,
                toLongitude
        );

        // Hai điểm trùng tọa độ thì không cần gọi Goong.
        if (from.equals(to)) {
            return new RouteResponse(
                    0,
                    0,
                    "0 m",
                    "0 phút",
                    "",
                    List.of()
            );
        }

        // Phân biệt A → B với B → A.
        // Phân biệt các phương tiện khác nhau.
        // Giữ nguyên độ chính xác GPS.
        return routes.get(
                new RouteKey(from, to, mode),
                this::loadRoute
        );
    }

    private RouteResponse loadRoute(RouteKey key) {

        // Một lần gọi cho cả tuyến chính
        // và các tuyến thay thế do Goong trả về.
        JsonNode body = request(
                DIRECTION,
                Map.of(
                        "origin", key.origin(),
                        "destination", key.destination(),
                        "vehicle", key.vehicle(),
                        "alternatives", "true"
                )
        );

        JsonNode data = body.path("routes");

        if (noResults(body)
                || (data.isArray() && data.isEmpty())) {

            throw new ApiException(
                    NOT_FOUND,
                    "Không tìm được đường đi giữa hai điểm"
            );
        }

        if (!data.isArray()) {
            throw unavailable();
        }

        List<RouteResponse> valid = new ArrayList<>();

        Set<String> seen = new HashSet<>();

        for (JsonNode node : data) {
            String line = node
                    .path("overview_polyline")
                    .path("points")
                    .asText("");

            // Loại bỏ tuyến thiếu geometry hoặc bị trùng.
            if (line.isBlank() || seen.contains(line)) {
                continue;
            }

            RouteResponse route = parseRoute(node, line);

            if (route != null) {
                seen.add(line);
                valid.add(route);
            }
        }

        if (valid.isEmpty()) {
            throw unavailable();
        }

        RouteResponse main = valid.removeFirst();

        // Goong chỉ trả một tuyến hợp lệ.
        if (valid.isEmpty()) {
            return main;
        }

        // Giữ các tuyến thay thế hợp lệ.
        return new RouteResponse(
                main.distanceMeters(),
                main.durationSeconds(),
                main.distanceText(),
                main.durationText(),
                main.polyline(),
                main.steps(),
                List.copyOf(valid)
        );
    }

    // =========================================================
    // 6. PHÂN TÍCH DỮ LIỆU TUYẾN ĐƯỜNG
    // =========================================================

    private static RouteResponse parseRoute(
            JsonNode route,
            String line) {

        JsonNode legs = route.path("legs");

        if (!legs.isArray() || legs.isEmpty()) {
            return null;
        }

        long meters = 0;
        long seconds = 0;

        List<RouteStep> steps = new ArrayList<>();

        for (JsonNode leg : legs) {
            JsonNode distance = leg
                    .path("distance")
                    .path("value");

            JsonNode duration = leg
                    .path("duration")
                    .path("value");

            if (!validMetric(distance)
                    || !validMetric(duration)) {
                return null;
            }

            meters += distance.asLong();
            seconds += duration.asLong();

            for (JsonNode node : leg.path("steps")) {
                RouteStep step = parseStep(node);

                if (step != null) {
                    steps.add(step);
                }
            }
        }

        String distanceText = formatDistanceVi(meters);

        String durationText = formatDurationVi(seconds);

        if (legs.size() == 1) {
            JsonNode leg = legs.get(0);

            distanceText = leg
                    .path("distance")
                    .path("text")
                    .asText(distanceText);

            durationText = leg
                    .path("duration")
                    .path("text")
                    .asText(durationText);
        }

        return new RouteResponse(
                meters,
                seconds,
                distanceText,
                durationText,
                line,
                List.copyOf(steps)
        );
    }

    private static boolean validMetric(JsonNode n) {
        return n.isNumber()
                && n.canConvertToLong()
                && n.asDouble() >= 0;
    }

    private static RouteStep parseStep(JsonNode step) {
        JsonNode start = step.path("start_location");

        JsonNode end = step.path("end_location");

        if (!validLocation(start)
                || !validLocation(end)) {
            return null;
        }

        return new RouteStep(
                plainText(
                        step.path("html_instructions")
                                .asText("")
                ),

                step.path("maneuver")
                        .asText(null),

                step.path("distance")
                        .path("value")
                        .asLong(),

                step.path("duration")
                        .path("value")
                        .asLong(),

                step.path("distance")
                        .path("text")
                        .asText(null),

                start.path("lat").asDouble(),
                start.path("lng").asDouble(),

                end.path("lat").asDouble(),
                end.path("lng").asDouble()
        );
    }

    // =========================================================
    // 7. QUẢN LÝ REQUEST VÀ GIỚI HẠN GOONG
    // =========================================================

    private JsonNode request(
            String path,
            Map<String, String> params) {

        // Chỉ kiểm tra thời gian tạm dừng
        // khi chưa có kết quả trong cache.

        if (rateLimits.getIfPresent(path) != null) {
            throw limited();
        }

        if (gatewayErrors.getIfPresent(path) != null) {
            throw unavailable();
        }

        JsonNode body;

        try {
            body = goong.get(path, params);

        } catch (ApiException e) {

            if (e.getStatus() == TOO_MANY_REQUESTS) {
                rateLimits.put(path, true);

                throw limited();
            }

            if (e.getStatus() == BAD_GATEWAY) {
                gatewayErrors.put(path, true);
            }

            throw e;
        }

        if (body == null || !body.isObject()) {
            throw unavailable();
        }

        String status = body
                .path("status")
                .asText("OK")
                .trim()
                .toUpperCase(Locale.ROOT);

        // Phát hiện các mã giới hạn được trả về trong JSON.
        if (LIMITS.contains(status)
                || body.path("code").asInt() == 429
                || body.path("error")
                .path("code")
                .asInt() == 429) {

            rateLimits.put(path, true);

            throw limited();
        }

        if (!"OK".equals(status)
                && !"200".equals(status)
                && !noResults(body)) {

            throw unavailable();
        }

        return body;
    }

    private static boolean noResults(JsonNode body) {
        String status = body.path("status")
                .asText("");

        return "ZERO_RESULTS".equalsIgnoreCase(status)
                || "NOT_FOUND".equalsIgnoreCase(status);
    }

    private static ApiException limited() {
        return new ApiException(
                TOO_MANY_REQUESTS,
                "Dịch vụ bản đồ đang giới hạn lượt gọi. Vui lòng thử lại sau."
        );
    }

    private static ApiException unavailable() {
        return new ApiException(
                BAD_GATEWAY,
                "Không lấy được dữ liệu bản đồ, vui lòng thử lại sau"
        );
    }

    // =========================================================
    // 8. KIỂM TRA DỮ LIỆU ĐẦU VÀO
    // =========================================================

    private static String keyword(String value) {
        if (value == null
                || value.trim().length() < 2) {

            throw new ApiException(
                    BAD_REQUEST,
                    "Vui lòng nhập ít nhất 2 ký tự"
            );
        }

        return value.trim();
    }

    private static boolean validLocation(JsonNode p) {
        return validPoint(
                p.path("lat").asDouble(Double.NaN),
                p.path("lng").asDouble(Double.NaN)
        );
    }

    private static boolean validPoint(
            double lat,
            double lng) {

        return Double.isFinite(lat)
                && Double.isFinite(lng)
                && Math.abs(lat) <= 90
                && Math.abs(lng) <= 180;
    }

    private static String point(
            double lat,
            double lng) {

        if (!validPoint(lat, lng)) {
            throw new ApiException(
                    BAD_REQUEST,
                    "Tọa độ không hợp lệ"
            );
        }

        return lat + "," + lng;
    }

    private static GeoLocation locationOf(
            JsonNode node,
            String fallbackId,
            double lat,
            double lng) {

        String address = node
                .path("formatted_address")
                .asText("");

        return new GeoLocation(
                node.path("place_id")
                        .asText(fallbackId),

                node.path("name")
                        .asText(address),

                address,

                lat,

                lng
        );
    }

    // =========================================================
    // 9. ĐỊNH DẠNG KHOẢNG CÁCH VÀ THỜI GIAN
    // =========================================================

    private static String formatDistanceVi(long meters) {
        return meters >= 1000
                ? String.format(
                Locale.US,
                "%.1f km",
                meters / 1000.0
        )
                : meters + " m";
    }

    private static String formatDurationVi(long seconds) {
        long minutes = Math.max(
                1,
                Math.round(seconds / 60.0)
        );

        if (minutes < 60) {
            return minutes + " phút";
        }

        long rest = minutes % 60;

        return minutes / 60
                + " giờ"
                + (rest == 0
                ? ""
                : " " + rest + " phút");
    }

    // =========================================================
    // 10. CHUYỂN HƯỚNG DẪN HTML THÀNH VĂN BẢN
    // =========================================================

    static String plainText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }

        return html
                .replaceAll("(?i)<(div|br|p)[^>]*>", " ")
                .replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replaceAll("\\s+", " ")
                .trim();
    }
}