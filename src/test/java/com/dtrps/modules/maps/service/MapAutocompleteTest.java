package com.dtrps.modules.maps.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.modules.maps.dto.AddressSuggestion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/** Unit test MapService.autocomplete — sheet Maps, UTC031–UTC035 trong Report5.1. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MapAutocompleteTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @Mock private GoongGateway goong;

  private MapService service;

  @BeforeEach
  void setUp() {
    service = new MapService(goong);
  }

  private void goongReturns(String body) throws Exception {
    JsonNode node = JSON.readTree(body);
    when(goong.get(eq("/Place/AutoComplete"), any())).thenReturn(node);
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> sentParams() {
    ArgumentCaptor<Map<String, String>> params = ArgumentCaptor.forClass(Map.class);
    verify(goong).get(eq("/Place/AutoComplete"), params.capture());
    return params.getValue();
  }

  @Test
  @DisplayName("UTC031 Goong returns a full prediction → title, subtitle, description and placeId mapped")
  void mapsPrediction() throws Exception {
    goongReturns(
        "{\"predictions\":[{\"place_id\":\"p1\",\"description\":\"Bà Nà Hills, Đà Nẵng\","
            + "\"structured_formatting\":{\"main_text\":\"Bà Nà Hills\","
            + "\"secondary_text\":\"Đà Nẵng\"}}]}");

    List<AddressSuggestion> result = service.autocomplete("Bà Nà", null, null);

    assertThat(result).hasSize(1);
    assertThat(result.get(0).placeId()).isEqualTo("p1");
    assertThat(result.get(0).title()).isEqualTo("Bà Nà Hills");
    assertThat(result.get(0).subtitle()).isEqualTo("Đà Nẵng");
    assertThat(result.get(0).description()).isEqualTo("Bà Nà Hills, Đà Nẵng");
  }

  @Test
  @DisplayName("UTC032 Input has spaces around, no coordinates → trimmed input sent, limit 6, no location")
  void trimsInputWithoutLocation() throws Exception {
    goongReturns("{\"predictions\":[]}");

    service.autocomplete("  hội an  ", null, null);

    Map<String, String> params = sentParams();
    assertThat(params.get("input")).isEqualTo("hội an");
    assertThat(params.get("limit")).isEqualTo("6");
    assertThat(params).doesNotContainKey("location");
  }

  @Test
  @DisplayName("UTC033 Latitude and longitude both given → location=lat,lng sent to rank nearby results")
  void sendsLocation() throws Exception {
    goongReturns("{\"predictions\":[]}");

    service.autocomplete("cafe", 16.0544, 108.2022);

    assertThat(sentParams().get("location")).isEqualTo("16.0544,108.2022");
  }

  @Test
  @DisplayName("UTC034 Only latitude given → location not sent")
  void halfLocationIgnored() throws Exception {
    goongReturns("{\"predictions\":[]}");

    service.autocomplete("cafe", 16.0544, null);

    assertThat(sentParams()).doesNotContainKey("location");
  }

  @Test
  @DisplayName("UTC035 Prediction without structured_formatting → title falls back to description, subtitle empty")
  void fallsBackToDescription() throws Exception {
    goongReturns("{\"predictions\":[{\"place_id\":\"p2\",\"description\":\"Cầu Rồng, Đà Nẵng\"}]}");

    List<AddressSuggestion> result = service.autocomplete("cầu", null, null);

    assertThat(result.get(0).title()).isEqualTo("Cầu Rồng, Đà Nẵng");
    assertThat(result.get(0).subtitle()).isEmpty();
  }
}
