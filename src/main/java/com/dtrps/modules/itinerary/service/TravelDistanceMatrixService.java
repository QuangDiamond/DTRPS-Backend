package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.maps.service.GeoDistance;
import com.dtrps.modules.maps.service.GoongGateway;
import com.dtrps.modules.poi.entity.Place;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class TravelDistanceMatrixService {

    // Cảnh báo khi một chặng di chuyển quá 60 phút
    public static final int FAR_MINUTES = 60;

    // Cảnh báo khi tổng thời gian di chuyển trong ngày quá 120 phút
    public static final int DAILY_TRAVEL_WARNING = 120;

    // Thời gian dự phòng khi không có tọa độ
    static final int UNKNOWN_LEG_BUFFER_MINUTES = 30;

    // Giới hạn số lượng địa điểm mỗi lần gọi API
    private static final int BLOCK_SIZE = 5;

    // Giới hạn số request Goong
    private static final int MAX_REQUESTS = 36;

    private final GoongGateway goong;

    public TravelDistanceMatrixService(GoongGateway goong) {
        this.goong = goong;
    }

    // =====================================================
    // THÔNG TIN MỘT CHẶNG DI CHUYỂN
    // =====================================================

    public record Leg(
            Integer minutes,
            double meters,
            boolean estimated
    ) {

        // Thời gian dùng cho thuật toán xếp lịch
        int planningMinutes() {
            return minutes == null
                    ? UNKNOWN_LEG_BUFFER_MINUTES
                    : minutes;
        }

        // Khoảng cách trả về cho Frontend
        public Long distanceMeters() {

            if (!Double.isFinite(meters) || meters < 0) {
                return null;
            }

            return Math.round(meters);
        }
    }

    private record Key(Long from, Long to) {
    }

    // =====================================================
    // MA TRẬN KHOẢNG CÁCH
    // =====================================================

    public static final class Matrix {

        private final Map<Key, Leg> legs;
        private final String transport;

        private Matrix(
                Map<Key, Leg> legs,
                String transport
        ) {
            this.legs = new HashMap<>(legs);
            this.transport = transport;
        }

        public Leg leg(Place a, Place b) {

            // Hai địa điểm giống nhau
            if (Objects.equals(
                    a.getPlaceId(),
                    b.getPlaceId()
            )) {
                return new Leg(0, 0, false);
            }

            Key key = new Key(
                    a.getPlaceId(),
                    b.getPlaceId()
            );

            return legs.computeIfAbsent(
                    key,
                    ignored -> fallback(a, b, transport)
            );
        }

        // Khoảng cách thời gian giữa hai địa điểm
        // Xét cả chiều đi và chiều về
        public int separation(Place a, Place b) {

            return Math.max(
                    leg(a, b).planningMinutes(),
                    leg(b, a).planningMinutes()
            );
        }
    }

    // =====================================================
    // XÂY DỰNG MA TRẬN KHOẢNG CÁCH
    // =====================================================

    public Matrix build(
            TravelPlan plan,
            List<Place> places
    ) {

        String transport = "car";

        if (plan.getRecommendationOptions() != null) {

            transport = plan.getRecommendationOptions()
                    .selectedTransports()
                    .stream()
                    .findFirst()
                    .orElse("car");
        }

        String vehicle = switch (transport) {

            case "car" -> "car";

            case "motorbike" -> "bike";

            default -> null;
        };

        Map<Key, Leg> result = new HashMap<>();

        // Chỉ lấy những địa điểm có tọa độ hợp lệ
        // Đồng thời loại bỏ địa điểm trùng lặp

        List<Place> valid = places.stream()
                .filter(Objects::nonNull)
                .filter(TravelDistanceMatrixService::validCoordinates)
                .collect(Collectors.toMap(
                        Place::getPlaceId,
                        p -> p,
                        (a, b) -> a,
                        LinkedHashMap::new
                ))
                .values()
                .stream()
                .toList();

        int blocks =
                (valid.size() + BLOCK_SIZE - 1)
                        / BLOCK_SIZE;

        // Không gọi Goong nếu không đủ điều kiện

        if (goong == null
                || vehicle == null
                || valid.size() < 2
                || blocks * (long) blocks > MAX_REQUESTS) {

            return new Matrix(result, transport);
        }

        // Giới hạn thời gian bắt đầu các request trong 12 giây

        long deadline =
                System.nanoTime() + 12_000_000_000L;

        try {

            for (int i = 0;
                 i < valid.size();
                 i += BLOCK_SIZE) {

                List<Place> origins = valid.subList(
                        i,
                        Math.min(
                                i + BLOCK_SIZE,
                                valid.size()
                        )
                );

                for (int j = 0;
                     j < valid.size();
                     j += BLOCK_SIZE) {

                    if (System.nanoTime() >= deadline) {
                        return new Matrix(result, transport);
                    }

                    List<Place> destinations = valid.subList(
                            j,
                            Math.min(
                                    j + BLOCK_SIZE,
                                    valid.size()
                            )
                    );

                    // Gọi Goong Distance Matrix API

                    JsonNode response = goong.get(
                            "/v2/distancematrix",
                            Map.of(
                                    "origins",
                                    coordinates(origins),

                                    "destinations",
                                    coordinates(destinations),

                                    "vehicle",
                                    vehicle
                            )
                    );

                    if (response == null
                            || !response.path("rows").isArray()) {

                        return new Matrix(result, transport);
                    }

                    JsonNode rows = response.path("rows");

                    for (int r = 0;
                         r < origins.size();
                         r++) {

                        for (int c = 0;
                             c < destinations.size();
                             c++) {

                            JsonNode element = rows.path(r)
                                    .path("elements")
                                    .path(c);

                            JsonNode seconds =
                                    element.path("duration")
                                            .path("value");

                            JsonNode meters =
                                    element.path("distance")
                                            .path("value");

                            // Kiểm tra dữ liệu Goong trả về

                            if (!"OK".equals(
                                    element.path("status").asText()
                            )
                                    || !seconds.isNumber()
                                    || !meters.isNumber()
                                    || seconds.asDouble() < 0
                                    || meters.asDouble() < 0) {

                                continue;
                            }

                            int minutes = (int) Math.ceil(
                                    seconds.asDouble() / 60.0
                            );

                            result.put(
                                    new Key(
                                            origins.get(r).getPlaceId(),
                                            destinations.get(c).getPlaceId()
                                    ),
                                    new Leg(
                                            Math.max(1, minutes),
                                            meters.asDouble(),
                                            false
                                    )
                            );
                        }
                    }
                }
            }

        } catch (ApiException ex) {

            // Goong lỗi hoặc hết quota.
            // Giữ lại các kết quả đã lấy được.
            // Những tuyến còn thiếu sẽ dùng fallback.
        }

        return new Matrix(result, transport);
    }

    // =====================================================
    // CHUYỂN DANH SÁCH ĐỊA ĐIỂM THÀNH CHUỖI TỌA ĐỘ
    // =====================================================

    private static String coordinates(
            List<Place> places
    ) {

        return places.stream()
                .map(p -> p.getLatitude()
                        + ","
                        + p.getLongitude())
                .collect(Collectors.joining("|"));
    }

    // =====================================================
    // KIỂM TRA TỌA ĐỘ HỢP LỆ
    // =====================================================

    private static boolean validCoordinates(
            Place place
    ) {

        return place.getLatitude() != null
                && place.getLongitude() != null
                && Double.isFinite(place.getLatitude())
                && Double.isFinite(place.getLongitude())
                && Math.abs(place.getLatitude()) <= 90
                && Math.abs(place.getLongitude()) <= 180;
    }

    // =====================================================
    // ƯỚC TÍNH KHI KHÔNG CÓ DỮ LIỆU GOONG
    // =====================================================

    private static Leg fallback(
            Place a,
            Place b,
            String transport
    ) {

        // Thiếu tọa độ thì không tự gán 90 phút nữa

        if (!validCoordinates(a)
                || !validCoordinates(b)) {

            return new Leg(
                    null,
                    -1,
                    false
            );
        }

        // Tính khoảng cách đường chim bay bằng Haversine
        // Nhân hệ số 1.3 để ước lượng đường thực tế

        double meters = GeoDistance.meters(
                a.getLatitude(),
                a.getLongitude(),
                b.getLatitude(),
                b.getLongitude()
        ) * 1.3;

        // Tốc độ trung bình theo phương tiện (km/h)

        double speed = switch (transport) {

            case "walk" -> 4.5;

            case "motorbike" -> 30;

            default -> 25;
        };

        // Chuyển khoảng cách thành thời gian di chuyển

        int minutes = Math.max(
                5,
                (int) Math.ceil(
                        meters / 1000 / speed * 60
                )
        );

        return new Leg(
                minutes,
                meters,
                true
        );
    }
}