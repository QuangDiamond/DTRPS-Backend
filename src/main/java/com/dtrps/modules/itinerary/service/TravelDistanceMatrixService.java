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

    public static final int FAR_MINUTES = 60;
    public static final int DAILY_TRAVEL_WARNING = 120;

    private static final int BLOCK_SIZE = 5;
    private static final int MAX_REQUESTS = 36;

    private final GoongGateway goong;

    public TravelDistanceMatrixService(GoongGateway goong) {
        this.goong = goong;
    }

    public record Leg(
            int minutes,
            double meters,
            boolean estimated
    ) {

        public Long distanceMeters() {

            if (!Double.isFinite(meters) || meters < 0) {
                return null;
            }

            return Math.round(meters);
        }
    }

    private record Key(Long from, Long to) {}

    public static final class Matrix {

        private final Map<Key, Leg> legs;
        private final String transport;

        private Matrix(Map<Key, Leg> legs, String transport) {
            this.legs = new HashMap<>(legs);
            this.transport = transport;
        }

        public Leg leg(Place a, Place b) {

            if (Objects.equals(a.getPlaceId(), b.getPlaceId())) {
                return new Leg(0, 0, false);
            }

            Key key = new Key(a.getPlaceId(), b.getPlaceId());

            return legs.computeIfAbsent(
                    key,
                    ignored -> fallback(a, b, transport)
            );
        }

        public int separation(Place a, Place b) {
            return Math.max(
                    leg(a, b).minutes(),
                    leg(b, a).minutes()
            );
        }
    }

    public Matrix build(TravelPlan plan, List<Place> places) {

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

        int blocks = (valid.size() + BLOCK_SIZE - 1) / BLOCK_SIZE;

        if (goong == null
                || vehicle == null
                || valid.size() < 2
                || blocks * (long) blocks > MAX_REQUESTS) {

            return new Matrix(result, transport);
        }

        long deadline = System.nanoTime() + 12_000_000_000L;

        try {

            for (int i = 0; i < valid.size(); i += BLOCK_SIZE) {

                List<Place> origins = valid.subList(
                        i,
                        Math.min(i + BLOCK_SIZE, valid.size())
                );

                for (int j = 0; j < valid.size(); j += BLOCK_SIZE) {

                    if (System.nanoTime() >= deadline) {
                        return new Matrix(result, transport);
                    }

                    List<Place> destinations = valid.subList(
                            j,
                            Math.min(j + BLOCK_SIZE, valid.size())
                    );

                    JsonNode response = goong.get(
                            "/v2/distancematrix",
                            Map.of(
                                    "origins", coordinates(origins),
                                    "destinations", coordinates(destinations),
                                    "vehicle", vehicle
                            )
                    );

                    if (response == null
                            || !response.path("rows").isArray()) {

                        return new Matrix(result, transport);
                    }

                    JsonNode rows = response.path("rows");

                    for (int r = 0; r < origins.size(); r++) {

                        for (int c = 0; c < destinations.size(); c++) {

                            JsonNode element = rows.path(r)
                                    .path("elements")
                                    .path(c);

                            JsonNode seconds = element.path("duration")
                                    .path("value");

                            JsonNode meters = element.path("distance")
                                    .path("value");

                            if (!"OK".equals(element.path("status").asText())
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

            // Goong lỗi hoặc hết quota:
            // giữ các kết quả đã lấy được.
            // Những tuyến còn thiếu sẽ sử dụng ước lượng.
        }

        return new Matrix(result, transport);
    }

    private static String coordinates(List<Place> places) {

        return places.stream()
                .map(p -> p.getLatitude() + "," + p.getLongitude())
                .collect(Collectors.joining("|"));
    }

    private static boolean validCoordinates(Place place) {

        return place.getLatitude() != null
                && place.getLongitude() != null
                && Double.isFinite(place.getLatitude())
                && Double.isFinite(place.getLongitude())
                && Math.abs(place.getLatitude()) <= 90
                && Math.abs(place.getLongitude()) <= 180;
    }

    private static Leg fallback(
            Place a,
            Place b,
            String transport
    ) {

        if (!validCoordinates(a) || !validCoordinates(b)) {
            return new Leg(90, -1, true);
        }

        double meters = GeoDistance.meters(
                a.getLatitude(),
                a.getLongitude(),
                b.getLatitude(),
                b.getLongitude()
        ) * 1.3;

        double speed = switch (transport) {
            case "walk" -> 4.5;
            case "motorbike" -> 30;
            default -> 25;
        };

        int minutes = Math.max(
                5,
                (int) Math.ceil(meters / 1000 / speed * 60)
        );

        return new Leg(minutes, meters, true);
    }
}