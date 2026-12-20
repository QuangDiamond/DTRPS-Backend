package com.dtrps.modules.maps.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.maps.dto.NearbyPlace;
import com.dtrps.modules.maps.dto.RouteResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpStatus.*;

@ExtendWith(MockitoExtension.class)
class MapServiceNearbyTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final double LAT = 16.0544;
    private static final double LNG = 108.2022;

    private static final String AUTO = "/Place/AutoComplete";
    private static final String DETAIL = "/Place/Detail";
    private static final String DIR = "/Direction";
    private static final String GEO = "/Geocode";

    @Mock
    GoongGateway goong;

    private final AtomicLong clock = new AtomicLong();

    private MapService service;

    @BeforeEach
    void setUp() {
        service = new MapService(goong, clock::get);
    }

    // =========================================================
    // 1. CÁC HÀM HỖ TRỢ KIỂM THỬ
    // =========================================================

    private void advance(int seconds) {
        clock.addAndGet(
                TimeUnit.SECONDS.toNanos(seconds)
        );
    }

    private void calls(String path, int count) {
        verify(goong, times(count))
                .get(eq(path), anyMap());
    }

    private void expectError(
            HttpStatus status,
            Executable action) {

        var error = assertThrows(
                ApiException.class,
                action
        );

        assertThat(error.getStatus())
                .isEqualTo(status);
    }

    private void predictions(String... ids) {
        var body = JSON.createObjectNode();

        var list = body.putArray("predictions");

        for (String id : ids) {
            var p = list.addObject()
                    .put("place_id", id);

            p.putObject("structured_formatting")
                    .put("main_text", "Gợi ý " + id);
        }

        when(goong.get(eq(AUTO), anyMap()))
                .thenReturn(body);
    }

    private void detail(
            String id,
            String name,
            double metersNorth) {

        var body = JSON.createObjectNode();

        var result = body.putObject("result");

        result.put("place_id", id)
                .put("name", name)
                .put("formatted_address", "Địa chỉ " + id);

        result.putObject("geometry")
                .putObject("location")
                .put("lat", LAT + metersNorth / 111_195.0)
                .put("lng", LNG);

        doReturn(body)
                .when(goong)
                .get(
                        DETAIL,
                        Map.of("place_id", id)
                );
    }

    private List<NearbyPlace> nearby(int radius) {
        return service.nearby(
                LAT,
                LNG,
                "ATM",
                radius
        );
    }

    private JsonNode route(
            long meters,
            long seconds,
            String line,
            JsonNode... steps) {

        var node = JSON.createObjectNode();

        node.putObject("overview_polyline")
                .put("points", line);

        var leg = node.putArray("legs")
                .addObject();

        leg.putObject("distance")
                .put("value", meters)
                .put("text", meters + " m");

        leg.putObject("duration")
                .put("value", seconds)
                .put("text", seconds + " giây");

        leg.putArray("steps")
                .addAll(List.of(steps));

        return node;
    }

    private JsonNode routes(JsonNode... entries) {
        var body = JSON.createObjectNode();

        body.putArray("routes")
                .addAll(List.of(entries));

        return body;
    }

    private ObjectNode step(String instruction) {
        var node = JSON.createObjectNode();

        node.put("html_instructions", instruction)
                .put("maneuver", "turn-right");

        node.putObject("distance")
                .put("value", 300)
                .put("text", "300 m");

        node.putObject("duration")
                .put("value", 60);

        node.putObject("start_location")
                .put("lat", 16.05)
                .put("lng", 108.2);

        node.putObject("end_location")
                .put("lat", 16.051)
                .put("lng", 108.201);

        return node;
    }

    private RouteResponse directions(String vehicle) {
        return service.directions(
                16.05,
                108.2,
                16.06,
                108.22,
                vehicle
        );
    }

    private RouteResponse mainRoute() {
        return directions("car");
    }

    // =========================================================
    // 2. KIỂM THỬ TÌM TIỆN ÍCH GẦN ĐÂY
    // =========================================================

    @Test
    @DisplayName("UTC010 Sắp xếp tiện ích theo khoảng cách tăng dần")
    void nearby_sortedByDistance() {
        predictions("far", "near", "mid");

        detail("far", "Xăng Xa", 3000);
        detail("near", "Xăng Gần", 500);
        detail("mid", "Xăng Giữa", 1500);

        var result = service.nearby(
                LAT,
                LNG,
                "cây xăng",
                5
        );

        assertThat(result)
                .extracting(NearbyPlace::placeId)
                .containsExactly("near", "mid", "far");

        assertThat(result.getFirst().name())
                .isEqualTo("Xăng Gần");

        assertThat(result.getFirst().address())
                .isEqualTo("Địa chỉ near");

        assertThat(result.getFirst().distanceMeters())
                .isBetween(495L, 505L);
    }

    @Test
    @DisplayName("UTC011 Tên rỗng thì dùng tên trong gợi ý")
    void nearby_nameFallsBackToMainText() {
        predictions("p1");

        detail("p1", "", 300);

        assertThat(nearby(5))
                .extracting(NearbyPlace::name)
                .containsExactly("Gợi ý p1");
    }

    @Test
    @DisplayName("UTC012 Có 8 gợi ý thì lấy tối đa 5 địa điểm")
    void nearby_limitedToFive() {
        predictions(
                "a", "b", "c", "d",
                "e", "f", "g", "h"
        );

        for (String id : List.of(
                "a", "b", "c", "d", "e"
        )) {
            detail(id, "ATM " + id, 200);
        }

        assertThat(nearby(5)).hasSize(5);

        calls(DETAIL, 5);
    }

    @Test
    @DisplayName("UTC013 Bán kính 1 km với biên độ hiện tại giữ 1.400 m, loại 1.600 m")
    void nearby_filtersOutsideRadius() {
        predictions("in", "out");

        detail("in", "Gần", 1400);
        detail("out", "Xa", 1600);

        assertThat(nearby(1))
                .extracting(NearbyPlace::placeId)
                .containsExactly("in");
    }

    @Test
    @DisplayName("UTC014 Không có gợi ý thì không gọi lấy chi tiết")
    void nearby_empty() {
        predictions();

        assertThat(nearby(5)).isEmpty();

        calls(DETAIL, 0);
    }

    @Test
    @DisplayName("UTC015 Bỏ gợi ý thiếu mã địa điểm")
    void nearby_skipsBlankPlaceId() {
        predictions("", "  ", "ok");

        detail("ok", "ATM", 400);

        assertThat(nearby(5))
                .extracting(NearbyPlace::placeId)
                .containsExactly("ok");

        calls(DETAIL, 1);
    }

    @Test
    @DisplayName("UTC016 Một điểm thiếu chi tiết vẫn giữ các điểm hợp lệ")
    void nearby_skipsFailedDetail() {
        predictions("bad", "ok");

        var empty = JSON.createObjectNode();

        empty.putObject("result");

        doReturn(empty)
                .when(goong)
                .get(
                        DETAIL,
                        Map.of("place_id", "bad")
                );

        detail("ok", "ATM", 400);

        assertThat(nearby(5))
                .extracting(NearbyPlace::placeId)
                .containsExactly("ok");
    }

    // =========================================================
    // 3. KIỂM THỬ CHỈ ĐƯỜNG VÀ TUYẾN THAY THẾ
    // =========================================================

    @Test
    @DisplayName("UTC024 Một phản hồi có tuyến chính và hai tuyến thay thế")
    void directions_withAlternatives() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "main"),
                                route(3500, 540, "alt1"),
                                route(4200, 700, "alt2")
                        )
                );

        var r = mainRoute();

        assertThat(r.polyline())
                .isEqualTo("main");

        assertThat(r.distanceMeters())
                .isEqualTo(3000);

        assertThat(r.alternatives())
                .extracting(RouteResponse::polyline)
                .containsExactly("alt1", "alt2");

        assertThat(
                r.alternatives().getFirst().distanceMeters()
        ).isEqualTo(3500);

        assertThat(
                r.alternatives().getLast().durationSeconds()
        ).isEqualTo(700);

        calls(DIR, 1);
    }

    @Test
    @DisplayName("UTC025 Chỉ có một tuyến thì không gọi thêm để tạo đường vòng")
    void directions_singleRoute() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "main")
                        )
                );

        assertThat(mainRoute().alternatives())
                .isEmpty();

        calls(DIR, 1);
    }

    @Test
    @DisplayName("UTC026 Chuẩn hóa BIKE và chỉ gọi Directions một lần")
    void directions_sendsVehicle() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "main")
                        )
                );

        directions("BIKE");

        verify(goong).get(
                DIR,
                Map.of(
                        "origin", "16.05,108.2",
                        "destination", "16.06,108.22",
                        "vehicle", "bike",
                        "alternatives", "true"
                )
        );

        calls(DIR, 1);
    }

    @Test
    @DisplayName("UTC027 Chuyển chỉ dẫn HTML sang văn bản thường")
    void directions_stepsArePlainText() {
        var turn = step(
                "Rẽ <b>phải</b> vào Nguyễn Văn Linh"
        );

        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(300, 60, "p", turn)
                        )
                );

        var s = mainRoute().steps().getFirst();

        assertThat(s.instruction())
                .isEqualTo("Rẽ phải vào Nguyễn Văn Linh");

        assertThat(s.maneuver())
                .isEqualTo("turn-right");

        assertThat(s.distanceMeters())
                .isEqualTo(300);
    }

    @Test
    @DisplayName("UTC028 Bỏ chỉ dẫn thiếu tọa độ và giữ đúng thứ tự")
    void directions_skipsInvalidStep() {
        var bad = step("Thiếu tọa độ");

        bad.remove("end_location");

        var path = route(
                900,
                180,
                "p",
                step("Đi thẳng"),
                bad,
                step("Rẽ phải")
        );

        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(routes(path));

        assertThat(mainRoute().steps())
                .extracting(s -> s.instruction())
                .containsExactly("Đi thẳng", "Rẽ phải");
    }

    // =========================================================
    // 4. KIỂM THỬ CACHE TUYẾN ĐƯỜNG
    // =========================================================

    @Test
    @DisplayName("Cache tuyến hết hạn 60 giây sau khi ghi")
    void routeCacheExpiresAfterWrite() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(route(30000, 1600, "old")),
                        routes(route(30000, 1800, "new"))
                );

        assertThat(mainRoute().polyline())
                .isEqualTo("old");

        // Giả lập thời gian đã trôi qua 59 giây.
        advance(59);

        assertThat(directions(" CAR ").polyline())
                .isEqualTo("old");

        assertThat(directions(null).polyline())
                .isEqualTo("old");

        // Cache còn hiệu lực.
        calls(DIR, 1);

        // Đủ 60 giây, cache hết hạn.
        advance(1);

        assertThat(mainRoute().polyline())
                .isEqualTo("new");

        calls(DIR, 2);
    }

    @Test
    @DisplayName("Cache phân biệt chiều đi, phương tiện và tọa độ")
    void routeKeysArePreciseAndDirectional() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(route(3000, 600, "forward")),
                        routes(route(3100, 630, "reverse")),
                        routes(route(2900, 520, "bike")),
                        routes(route(3010, 605, "moved"))
                );

        // A → B bằng ô tô.
        assertThat(mainRoute().polyline())
                .isEqualTo("forward");

        // B → A bằng ô tô.
        assertThat(
                service.directions(
                        16.06,
                        108.22,
                        16.05,
                        108.2,
                        "car"
                ).polyline()
        ).isEqualTo("reverse");

        // A → B bằng xe máy.
        assertThat(directions("BIKE").polyline())
                .isEqualTo("bike");

        // Vị trí xuất phát đã thay đổi.
        assertThat(
                service.directions(
                        16.050001,
                        108.2,
                        16.06,
                        108.22,
                        "car"
                ).polyline()
        ).isEqualTo("moved");

        // Lấy lại tuyến đầu tiên từ cache.
        assertThat(mainRoute().polyline())
                .isEqualTo("forward");

        calls(DIR, 4);
    }

    @Test
    @DisplayName("Tám yêu cầu cùng tuyến đồng thời chỉ gọi Goong một lần")
    void concurrentDirectionsShareOneCall() throws Exception {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "main")
                        )
                );

        var gate = new CyclicBarrier(8);

        try (var pool = Executors.newFixedThreadPool(8)) {

            List<Future<RouteResponse>> jobs =
                    new ArrayList<>();

            for (int i = 0; i < 8; i++) {
                jobs.add(
                        pool.submit(() -> {
                            gate.await(
                                    10,
                                    TimeUnit.SECONDS
                            );

                            return mainRoute();
                        })
                );
            }

            for (var job : jobs) {
                assertThat(
                        job.get(
                                15,
                                TimeUnit.SECONDS
                        ).polyline()
                ).isEqualTo("main");
            }
        }

        // 8 request nhưng chỉ gọi Goong 1 lần.
        calls(DIR, 1);
    }

    @Test
    @DisplayName("Điểm trùng hoặc dữ liệu đầu vào sai không tốn lượt gọi")
    void invalidOrIdenticalPointsDoNotSpendRequests() {
        var r = service.directions(
                LAT,
                LNG,
                LAT,
                LNG,
                "car"
        );

        assertThat(r.durationSeconds()).isZero();

        assertThat(r.distanceMeters()).isZero();

        expectError(
                BAD_REQUEST,
                () -> service.directions(
                        Double.NaN,
                        LNG,
                        LAT,
                        LNG,
                        "car"
                )
        );

        expectError(
                BAD_REQUEST,
                () -> service.directions(
                        LAT,
                        -181,
                        LAT,
                        LNG,
                        "car"
                )
        );

        expectError(
                BAD_REQUEST,
                () -> service.directions(
                        LAT,
                        LNG,
                        91,
                        LNG,
                        "car"
                )
        );

        expectError(
                BAD_REQUEST,
                () -> directions("plane")
        );

        verifyNoInteractions(goong);
    }

    // =========================================================
    // 5. KIỂM THỬ OVER RATE LIMIT
    // =========================================================

    @Test
    @DisplayName("Tạm dừng Directions 30 giây, vẫn đọc cache và chi tiết địa điểm")
    void limitPausesOnlyDirectionsAndLeavesCacheReadable() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "main")
                        ),

                        JSON.createObjectNode()
                                .put("status", "OVER_RATE_LIMIT"),

                        routes(
                                route(5000, 720, "bike")
                        )
                );

        detail("ok", "Trạm xăng", 210);

        // Lần đầu lấy tuyến ô tô thành công.
        mainRoute();

        // Tuyến xe máy gặp giới hạn Goong.
        expectError(
                TOO_MANY_REQUESTS,
                () -> directions("bike")
        );

        advance(29);

        // Chưa hết 30 giây thì không gọi thêm.
        expectError(
                TOO_MANY_REQUESTS,
                () -> service.directions(
                        16,
                        108,
                        17,
                        109,
                        "car"
                )
        );

        // Tuyến cũ vẫn đọc được từ cache.
        assertThat(mainRoute().polyline())
                .isEqualTo("main");

        // API chi tiết địa điểm vẫn hoạt động.
        assertThat(service.place("ok").name())
                .isEqualTo("Trạm xăng");

        calls(DIR, 2);

        // Hết 30 giây cho phép thử lại.
        advance(1);

        assertThat(directions("bike").polyline())
                .isEqualTo("bike");

        calls(DIR, 3);
    }

    @Test
    @DisplayName("Gateway trả 429 thì tạm dừng 30 giây")
    void explicit429IsRecognized() {
        when(goong.get(eq(DIR), anyMap()))
                .thenThrow(
                        new ApiException(
                                TOO_MANY_REQUESTS,
                                "limit"
                        )
                )
                .thenReturn(
                        routes(
                                route(3000, 600, "retry")
                        )
                );

        expectError(
                TOO_MANY_REQUESTS,
                this::mainRoute
        );

        advance(29);

        expectError(
                TOO_MANY_REQUESTS,
                this::mainRoute
        );

        calls(DIR, 1);

        advance(1);

        assertThat(mainRoute().polyline())
                .isEqualTo("retry");

        calls(DIR, 2);
    }

    @Test
    @DisplayName("Giữ mã 502 và cho thử lại sau 5 giây")
    void gatewayErrorIsNotMislabelledAsQuota() {
        when(goong.get(eq(DIR), anyMap()))
                .thenThrow(
                        new ApiException(
                                BAD_GATEWAY,
                                "network error"
                        )
                )
                .thenReturn(
                        routes(
                                route(3000, 600, "recovered")
                        )
                );

        expectError(
                BAD_GATEWAY,
                this::mainRoute
        );

        advance(4);

        expectError(
                BAD_GATEWAY,
                this::mainRoute
        );

        calls(DIR, 1);

        advance(1);

        assertThat(mainRoute().polyline())
                .isEqualTo("recovered");

        calls(DIR, 2);
    }

    // =========================================================
    // 6. KIỂM THỬ DỮ LIỆU TUYẾN ĐƯỜNG KHÔNG HỢP LỆ
    // =========================================================

    @Test
    @DisplayName("Không lưu phản hồi lỗi hoặc tuyến rỗng vào cache")
    void routeErrorsAreNotCachedAsSuccess() {
        var emptyLegs = JSON.createObjectNode();

        emptyLegs.putObject("overview_polyline")
                .put("points", "empty");

        emptyLegs.putArray("legs");

        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        JSON.createObjectNode()
                                .put("status", "ZERO_RESULTS"),

                        routes(),

                        routes(
                                route(-1, 10, "bad")
                        ),

                        routes(emptyLegs),

                        routes(
                                route(3000, 600, "recovered")
                        )
                );

        expectError(
                NOT_FOUND,
                this::mainRoute
        );

        expectError(
                NOT_FOUND,
                this::mainRoute
        );

        expectError(
                BAD_GATEWAY,
                this::mainRoute
        );

        expectError(
                BAD_GATEWAY,
                this::mainRoute
        );

        assertThat(mainRoute().polyline())
                .isEqualTo("recovered");

        calls(DIR, 5);
    }

    @Test
    @DisplayName("Lọc tuyến trùng và tuyến hỏng ngay trong một phản hồi")
    void alternativesDeduplicateWithoutAdditionalCalls() {
        when(goong.get(eq(DIR), anyMap()))
                .thenReturn(
                        routes(
                                route(3000, 600, "A"),
                                route(3100, 650, "A"),
                                route(3400, 650, "B"),
                                route(3200, -1, "C"),
                                route(3300, 550, ""),
                                route(3300, 550, "B")
                        )
                );

        var r = mainRoute();

        assertThat(r.polyline())
                .isEqualTo("A");

        assertThat(r.alternatives())
                .extracting(RouteResponse::polyline)
                .containsExactly("B");

        // Không cho bên ngoài sửa danh sách đang được cache.
        assertThrows(
                UnsupportedOperationException.class,
                () -> r.alternatives().clear()
        );

        calls(DIR, 1);
    }

    // =========================================================
    // 7. KIỂM THỬ TỐI ƯU TÌM TIỆN ÍCH GẦN ĐÂY
    // =========================================================

    @Test
    @DisplayName("Dừng sau 5 lượt lấy chi tiết kể cả khi mọi điểm đều quá xa")
    void nearbyCapsAttemptsNotJustResults() {
        predictions(
                "a", "b", "c", "d",
                "e", "f", "g", "h"
        );

        for (String id : List.of(
                "a", "b", "c", "d", "e"
        )) {
            detail(id, "Xa", 4000);
        }

        assertThat(nearby(1)).isEmpty();

        calls(DETAIL, 5);
    }

    @Test
    @DisplayName("Loại mã trùng, cache gợi ý 30 giây và chi tiết 10 phút")
    void nearbyAvoidsDuplicateDetails() {
        predictions("a", "a", "b");

        detail("a", "Gần", 200);

        detail("b", "Xa", 500);

        assertThat(nearby(1))
                .extracting(NearbyPlace::placeId)
                .containsExactly("a", "b");

        assertThat(
                service.nearby(
                        LAT,
                        LNG,
                        " ATM ",
                        1
                )
        ).hasSize(2);

        assertThat(service.place("a").name())
                .isEqualTo("Gần");

        calls(AUTO, 1);
        calls(DETAIL, 2);

        // Sau 30 giây, cache tìm kiếm hết hạn.
        advance(30);

        nearby(1);

        calls(AUTO, 2);
        calls(DETAIL, 2);

        // Tổng thời gian 599 giây.
        advance(569);

        service.place("a");

        calls(DETAIL, 2);

        // Đủ 600 giây, cache chi tiết hết hạn.
        advance(1);

        service.place("a");

        calls(DETAIL, 3);
    }

    @Test
    @DisplayName("Bị giới hạn giữa chừng thì dừng và giữ điểm đã lấy được")
    void nearbyReturnsPartialResultsOnLimit() {
        predictions("a", "b", "c");

        detail("a", "ATM A", 200);

        doReturn(
                JSON.createObjectNode()
                        .put("status", "OVER_RATE_LIMIT")
        ).when(goong).get(
                DETAIL,
                Map.of("place_id", "b")
        );

        assertThat(nearby(3))
                .extracting(NearbyPlace::placeId)
                .containsExactly("a");

        calls(DETAIL, 2);

        expectError(
                TOO_MANY_REQUESTS,
                () -> service.place("c")
        );

        calls(DETAIL, 2);
    }

    @Test
    @DisplayName("Nếu bị giới hạn ngay điểm đầu thì báo 429")
    void nearbyReportsLimitWhenNothingWasLoaded() {
        predictions("a", "b");

        when(goong.get(eq(DETAIL), anyMap()))
                .thenReturn(
                        JSON.createObjectNode()
                                .put("code", 429)
                );

        expectError(
                TOO_MANY_REQUESTS,
                () -> nearby(3)
        );

        calls(DETAIL, 1);
    }

    // =========================================================
    // 8. KIỂM THỬ CACHE TÌM KIẾM VÀ ĐỊA CHỈ
    // =========================================================

    @Test
    @DisplayName("Cache gợi ý phân biệt vị trí, bán kính và loại tìm kiếm")
    void suggestionKeysIncludeAllSearchParameters() {
        predictions();

        service.autocomplete(
                "ATM",
                LAT,
                LNG
        );

        service.autocomplete(
                " ATM ",
                LAT,
                LNG
        );

        service.autocomplete(
                "ATM",
                LAT + 0.01,
                LNG
        );

        service.autocomplete(
                "ATM",
                null,
                null
        );

        nearby(1);

        nearby(2);

        calls(AUTO, 5);
    }

    @Test
    @DisplayName("Tra địa chỉ giữ nguyên tọa độ đã chọn và làm mới sau 60 giây")
    void reverseCacheKeepsTheSelectedPoint() {
        var body = JSON.createObjectNode();

        body.putArray("results")
                .addObject()
                .put("formatted_address", "Địa chỉ");

        when(goong.get(eq(GEO), anyMap()))
                .thenReturn(body);

        assertThat(
                service.reverse(LAT, LNG).latitude()
        ).isEqualTo(LAT);

        advance(59);

        assertThat(
                service.reverse(LAT, LNG).longitude()
        ).isEqualTo(LNG);

        calls(GEO, 1);

        advance(1);

        service.reverse(LAT, LNG);

        calls(GEO, 2);
    }
}