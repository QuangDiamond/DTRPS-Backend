package com.dtrps.modules.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dtrps.ApiTestBase;
import com.dtrps.modules.discovery.service.EmbeddingGateway;
import com.dtrps.modules.discovery.service.PlanProfileResolver;
import com.dtrps.exception.ApiException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class RecommendationConfigurationApiTest extends ApiTestBase {
  @MockitoBean private EmbeddingGateway embeddings;
  @Autowired private PlanProfileResolver profiles;
  @Autowired private DataSource dataSource;

  @Test
  void adminUpdatesCatalogueAndHistoricPlansKeepDisabledPace() throws Exception {
    String traveller = travellerToken();
    String admin = adminToken();
    String pace = "SUPER_RELAXED_" + UUID.randomUUID().toString().substring(0, 8);
    String oldPhrase = "nghỉ ngơi, ít di chuyển";
    String newPhrase = "ưu tiên không gian yên tĩnh";
    var create = Map.of("code", pace, "label", "Siêu thư giãn", "sortOrder", 21,
        "recommendationConfig", Map.of("semanticPhrase", oldPhrase, "placesPerDay", 2));
    postAs("/api/admin/form-options/PACE", traveller, create).andExpect(status().isForbidden());
    postAs("/api/admin/form-options/PACE", admin,
        Map.of("code", "MISSING_PACE", "label", "Thiếu dữ liệu",
            "recommendationConfig", Map.of("semanticPhrase", oldPhrase)))
        .andExpect(status().isBadRequest());
    long optionId = json(postAs("/api/admin/form-options/PACE", admin, create)
        .andExpect(status().isCreated())).path("id").asLong();
    String optionPath = "/api/admin/form-options/options/" + optionId;

    String answer = "OUTDOOR_" + UUID.randomUUID().toString().substring(0, 8);
    long question = json(postAs("/api/admin/preference-questions", admin,
        Map.of("code", answer, "title", "Bạn thích làm gì?")).andExpect(status().isCreated()))
        .path("id").asLong();
    postAs("/api/admin/preference-questions/" + question + "/options", admin,
        Map.of("code", answer, "label", "Công viên",
            "recommendationConfig", Map.of("semanticPhrase", "đi dạo trong công viên",
                "categoryCodes", List.of("park")))).andExpect(status().isCreated());
    postAs("/api/admin/form-options/DINING_STYLE", admin,
        Map.of("code", answer, "label", "Ẩm thực Hàn Quốc",
            "recommendationConfig", Map.of("semanticPhrase", "ẩm thực Hàn Quốc", "matchingKeywords", List.of("kimchi", "BBQ (Hàn)"))))
        .andExpect(status().isCreated());
    getAs("/api/reference/form-options/DINING_STYLE", null)
        .andExpect(jsonPath("$[?(@.code == '" + answer + "')]").isNotEmpty());
    long korean = place(admin, "Nhà hàng Hàn " + answer, "restaurant", "Phục vụ kimchi và BBQ (Hàn)");
    long denied = place(admin, "Quán ăn " + answer, "restaurant", "Đã ngừng phục vụ kimchi");
    long park = place(admin, "Công viên " + answer, "park", "Công viên có lối đi dạo");

    var day = LocalDate.now().plusDays(10);
    var fields = Map.of("title", "Hà Nội", "destination", "Hà Nội", "startDate", day.toString(),
        "endDate", day.plusDays(1).toString(), "groupSize", 2, "travelPace", pace,
        "categoryCodes", List.of(), "experiencePreferences", List.of(answer),
        "recommendationOptions", Map.of("provinceCodes", List.of("hanoi"), "diningStyles", List.of(answer),
            "transports", List.of("car"), "priority", "DEFAULT"));
    long planId = json(postAs("/api/travel-plans", traveller, fields)
        .andExpect(status().isCreated())).path("planId").asLong();
    String plan = "/api/travel-plans/" + planId;
    when(embeddings.embed(anyString())).thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "Test fallback"));
    getAs(plan + "/recommended-places", traveller).andExpect(status().isOk())
        .andExpect(jsonPath("$.needed").value(4)).andExpect(jsonPath("$.degraded").value(true))
        .andExpect(jsonPath("$.items[?(@.placeId == " + korean + ")]").isNotEmpty())
        .andExpect(jsonPath("$.items[?(@.placeId == " + denied + ")]").isEmpty())
        .andExpect(jsonPath("$.items[?(@.placeId == " + park + ")]").isNotEmpty());
    verify(embeddings).embed(ArgumentMatchers.argThat(text -> text.contains(oldPhrase)
        && text.contains("đi dạo trong công viên") && text.contains("ẩm thực Hàn Quốc")));
    long userId = json(getAs("/api/users/me", traveller)).path("id").asLong();
    assertThat(profiles.resolve(userId, planId).categoryCodes()).containsExactly("park");

    putAs(optionPath, admin, Map.of("label", "Siêu thư giãn", "sortOrder", 21,
        "recommendationConfig", Map.of("semanticPhrase", newPhrase, "placesPerDay", 2)))
        .andExpect(status().isOk());
    new ResourceDatabasePopulator(new ClassPathResource("db/recommendation-config.sql")).execute(dataSource);
    getAs(plan + "/recommended-places", traveller).andExpect(status().isOk());
    verify(embeddings).embed(ArgumentMatchers.argThat(text -> text.contains(newPhrase) && !text.contains(oldPhrase)));

    putAs(optionPath + "/status", admin, Map.of("active", false)).andExpect(status().isOk());
    getAs("/api/reference/form-options/PACE", null)
        .andExpect(jsonPath("$[?(@.code == '" + pace + "')]").isEmpty());
    postAs("/api/travel-plans", traveller, fields).andExpect(status().isBadRequest());
    putAs(plan, traveller, fields).andExpect(status().isOk());
    getAs(plan + "/recommended-places", traveller).andExpect(status().isOk())
        .andExpect(jsonPath("$.needed").value(4));
  }

  private long place(String admin, String name, String category, String description) throws Exception {
    return json(postAs("/api/admin/places", admin,
        Map.of("name", name, "categoryCode", category, "provinceCode", "hanoi",
            "address", "15 Hàng Bạc", "description", description, "status", "ACTIVE",
            "latitude", 21.034, "longitude", 105.853)).andExpect(status().isCreated()))
        .path("summary").path("id").asLong();
  }
}
