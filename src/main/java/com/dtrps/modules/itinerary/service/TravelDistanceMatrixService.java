package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.maps.service.GeoDistance;
import com.dtrps.modules.maps.service.GoongGateway;
import com.dtrps.modules.poi.entity.Place;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

@Service
public class TravelDistanceMatrixService {

    public static final int FAR_MINUTES = 60;
    public static final int DAILY_TRAVEL_WARNING = 120;
    static final int UNKNOWN_LEG_BUFFER_MINUTES = 30;

    // Các giới hạn này áp dụng riêng cho Distance Matrix
    // của một instance backend.
    private static final int BLOCK = 5;
    private static final int MAX_REQUESTS = 36;

    private static final long BUDGET =
            Duration.ofSeconds(12).toNanos();

    private static final long COOLDOWN =
            Duration.ofSeconds(30).toNanos();

    private final GoongGateway goong;

    private final Cache<Route, Leg> cache;

    private final ReentrantLock gate =
            new ReentrantLock(true);

    private final Ticker clock;

    private final long interval;

    private long nextCall;
    private long retryAt;

    // =====================================================
    // 1. KHỞI TẠO SERVICE VÀ CACHE
    // =====================================================

    @Autowired
    public TravelDistanceMatrixService(GoongGateway goong) {
        this(
                goong,
                Ticker.systemTicker(),
                Duration.ofMillis(250)
        );
    }

    TravelDistanceMatrixService(
            GoongGateway goong,
            Ticker clock,
            Duration spacing
    ) {
        this.goong = goong;
        this.clock = clock;

        interval = spacing.toNanos();

        nextCall = retryAt = clock.read();

        cache = Caffeine.newBuilder()
                .ticker(clock)
                .maximumSize(20_000)
                .expireAfterWrite(Duration.ofMinutes(30))
                .build();
    }

    // =====================================================
    // 2. THÔNG TIN MỘT CHẶNG DI CHUYỂN
    // =====================================================

    public record Leg(
            Integer minutes,
            double meters,
            boolean estimated
    ) {

        // Thời gian dùng để xếp lịch.
        // Nếu thiếu dữ liệu thì dành 30 phút dự phòng.
        int planningMinutes() {
            return minutes == null
                    ? UNKNOWN_LEG_BUFFER_MINUTES
                    : minutes;
        }

        // Khoảng cách trả về frontend.
        public Long distanceMeters() {
            return Double.isFinite(meters) && meters >= 0
                    ? Math.round(meters)
                    : null;
        }
    }

    // =====================================================
    // 3. TỌA ĐỘ ĐỊA ĐIỂM
    // =====================================================

    private record Point(double lat, double lng) {

        static Point of(Place p) {

            if (p == null
                    || p.getLatitude() == null
                    || p.getLongitude() == null) {
                return null;
            }

            double lat = p.getLatitude();
            double lng = p.getLongitude();

            return Math.abs(lat) <= 90
                    && Math.abs(lng) <= 180
                    ? new Point(lat, lng)
                    : null;
        }
    }

    // Khóa cache có hướng.
    // A -> B và B -> A được lưu riêng.
    // Thay đổi tọa độ hoặc phương tiện sẽ dùng khóa khác.

    private record Route(
            String vehicle,
            Point from,
            Point to
    ) {}

    // =====================================================
    // 4. MA TRẬN KHOẢNG CÁCH
    // =====================================================

    public static final class Matrix {

        private final Map<Route, Leg> legs =
                new HashMap<>();

        private final String vehicle;

        private Matrix(String vehicle) {
            this.vehicle = vehicle;
        }

        public Leg leg(Place a, Place b) {

            Point from = Point.of(a);
            Point to = Point.of(b);

            // Hai địa điểm giống nhau.
            if (a != null
                    && b != null
                    && (a == b
                    || a.getPlaceId() != null
                    && a.getPlaceId().equals(b.getPlaceId()))) {

                return new Leg(0, 0, false);
            }

            // Thiếu tọa độ thì không tự gán 90 phút.
            if (from == null || to == null) {
                return new Leg(null, -1, false);
            }

            // Hai địa điểm có cùng tọa độ.
            if (from.equals(to)) {
                return new Leg(0, 0, false);
            }

            // Nếu không có dữ liệu Goong thì ước lượng.
            return legs.computeIfAbsent(
                    new Route(vehicle, from, to),
                    r -> {

                        double meters = GeoDistance.meters(
                                from.lat(),
                                from.lng(),
                                to.lat(),
                                to.lng()
                        ) * 1.3;

                        double speed = switch (vehicle) {

                            case "walk" -> 4.5;

                            case "bike" -> 30;

                            default -> 25;
                        };

                        int minutes = (int) Math.ceil(
                                meters / 1000 * 60 / speed
                        );

                        return new Leg(
                                Math.max(5, minutes),
                                meters,
                                true
                        );
                    }
            );
        }

        // Xét thời gian di chuyển theo cả hai chiều.
        public int separation(Place a, Place b) {

            return Math.max(
                    leg(a, b).planningMinutes(),
                    leg(b, a).planningMinutes()
            );
        }
    }

    // =====================================================
    // 5. XÁC ĐỊNH PHƯƠNG TIỆN DI CHUYỂN
    // =====================================================

    private static String vehicle(TravelPlan plan) {

        var options = plan.getRecommendationOptions();

        List<String> modes = options == null
                ? List.of()
                : options.selectedTransports();

        // Cùng thứ tự ưu tiên với trang tổng quan.
        for (String mode : modes) {

            if ("car".equals(mode)) {
                return "car";
            }

            if ("motorbike".equals(mode)) {
                return "bike";
            }
        }

        return modes.isEmpty()
                ? "car"
                : Objects.toString(
                modes.getFirst(),
                "unknown"
        );
    }

    // =====================================================
    // 6. XÂY DỰNG MA TRẬN KHOẢNG CÁCH
    // =====================================================

    public Matrix build(
            TravelPlan plan,
            List<Place> places
    ) {

        Matrix matrix = new Matrix(
                vehicle(plan)
        );

        // Chỉ gọi Goong với phương tiện được hỗ trợ.
        if (goong == null
                || !Set.of("car", "bike")
                .contains(matrix.vehicle)) {

            return matrix;
        }

        // Loại bỏ tọa độ không hợp lệ và tọa độ trùng.
        var points = places.stream()
                .map(Point::of)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (points.size() < 2) {
            return matrix;
        }

        long deadline = clock.read() + BUDGET;

        int calls = 0;

        for (int i = 0; i < points.size(); i += BLOCK) {

            var from = points.subList(
                    i,
                    Math.min(i + BLOCK, points.size())
            );

            for (int j = 0; j < points.size(); j += BLOCK) {

                var to = points.subList(
                        j,
                        Math.min(j + BLOCK, points.size())
                );

                var missing = new ArrayList<Route>();

                // Kiểm tra cache trước khi gọi Goong.
                for (Point a : from) {

                    for (Point b : to) {

                        if (a.equals(b)) {
                            continue;
                        }

                        Route route = new Route(
                                matrix.vehicle,
                                a,
                                b
                        );

                        Leg hit = cache.getIfPresent(route);

                        if (hit == null) {
                            missing.add(route);
                        } else {
                            matrix.legs.put(route, hit);
                        }
                    }
                }

                // Đã có đủ dữ liệu hoặc đã hết số lần gọi.
                if (missing.isEmpty()
                        || calls >= MAX_REQUESTS) {

                    continue;
                }

                try {

                    long left = deadline - clock.read();

                    if (left <= 0
                            || !gate.tryLock(
                            left,
                            TimeUnit.NANOSECONDS
                    )) {

                        calls = MAX_REQUESTS;
                        continue;
                    }

                    try {

                        // Có thể request khác đã tải dữ liệu
                        // trong lúc request hiện tại đang chờ.
                        matrix.legs.putAll(
                                cache.getAllPresent(missing)
                        );

                        missing.removeAll(
                                matrix.legs.keySet()
                        );

                        if (missing.isEmpty()) {
                            continue;
                        }

                        // Kiểm tra thời gian chờ và rate limit.
                        if (!ready(deadline)) {

                            calls = MAX_REQUESTS;
                            continue;
                        }

                        calls++;

                        fetch(matrix, missing);

                    } finally {

                        gate.unlock();
                    }

                } catch (InterruptedException e) {

                    Thread.currentThread().interrupt();

                    calls = MAX_REQUESTS;
                }
            }
        }

        return matrix;
    }

    // =====================================================
    // 7. KIỂM SOÁT TẦN SUẤT GỌI GOONG
    // =====================================================

    private boolean ready(
            long deadline
    ) throws InterruptedException {

        long now = clock.read();

        // Goong đang trong thời gian tạm nghỉ.
        if (now < retryAt || nextCall >= deadline) {
            return false;
        }

        // Giãn cách các request.
        if (nextCall > now) {

            TimeUnit.NANOSECONDS.sleep(
                    nextCall - now
            );
        }

        // Không bắt đầu request mới nếu đã hết thời gian.
        if (clock.read() >= deadline) {
            return false;
        }

        nextCall = clock.read() + interval;

        return true;
    }

    // =====================================================
    // 8. GỌI GOONG DISTANCE MATRIX
    // =====================================================

    private void fetch(
            Matrix matrix,
            List<Route> missing
    ) {

        var from = missing.stream()
                .map(Route::from)
                .distinct()
                .toList();

        var to = missing.stream()
                .map(Route::to)
                .distinct()
                .toList();

        try {

            JsonNode data = goong.get(
                    "/v2/distancematrix",
                    Map.of(
                            "origins",
                            coordinates(from),

                            "destinations",
                            coordinates(to),

                            "vehicle",
                            matrix.vehicle
                    )
            );

            // Goong lỗi, hết hạn mức hoặc không có dữ liệu.
            if (data == null

                    || !"OK".equals(
                    data.path("status").asText("OK")
            )

                    || !data.path("rows").isArray()

                    || data.path("rows").isEmpty()) {

                retryAt = clock.read() + COOLDOWN;

                return;
            }

            JsonNode rows = data.path("rows");

            for (Route route : missing) {

                JsonNode cell = rows
                        .path(
                                from.indexOf(route.from())
                        )
                        .path("elements")
                        .path(
                                to.indexOf(route.to())
                        );

                // Kiểm tra rate limit tại từng chặng.
                if ("OVER_RATE_LIMIT".equals(
                        cell.path("status").asText()
                )) {

                    retryAt = clock.read() + COOLDOWN;

                    continue;
                }

                JsonNode seconds = cell
                        .path("duration")
                        .path("value");

                JsonNode meters = cell
                        .path("distance")
                        .path("value");

                // Bỏ qua dữ liệu không hợp lệ.
                if (!"OK".equals(
                        cell.path("status").asText()
                )

                        || !seconds.isNumber()

                        || !meters.isNumber()

                        || !Double.isFinite(
                        seconds.asDouble()
                )

                        || !Double.isFinite(
                        meters.asDouble()
                )

                        || seconds.asDouble() < 0

                        || meters.asDouble() < 0) {

                    continue;
                }

                int minutes = Math.max(
                        1,
                        (int) Math.ceil(
                                seconds.asDouble() / 60
                        )
                );

                Leg leg = new Leg(
                        minutes,
                        meters.asDouble(),
                        false
                );

                // Lưu kết quả vào ma trận hiện tại.
                matrix.legs.put(route, leg);

                // Chỉ cache dữ liệu hợp lệ từ Goong.
                cache.put(route, leg);
            }

        } catch (ApiException e) {

            // Giữ lại các chặng đã lấy được.
            // Những chặng còn thiếu sẽ dùng ước lượng.
            retryAt = clock.read() + COOLDOWN;
        }
    }

    // =====================================================
    // 9. CHUYỂN TỌA ĐỘ THÀNH CHUỖI GỬI GOONG
    // =====================================================

    private static String coordinates(
            List<Point> points
    ) {

        return points.stream()
                .map(
                        p -> p.lat() + "," + p.lng()
                )
                .collect(
                        Collectors.joining("|")
                );
    }
}