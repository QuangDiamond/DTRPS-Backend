package com.dtrps.modules.translate;

import com.dtrps.modules.discovery.config.OpenAiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Dịch tự động chuỗi Tiếng Việt → Tiếng Anh theo lô cho khu Du khách (mô tả địa điểm, nhận xét,
 * bảng giá…) kèm cache RAM:
 * 1. Ưu tiên Google Translate POST (miễn phí, 1 request cho cả đoạn nhiều dòng, giữ \n\n).
 * 2. Khi Google trả 429 / lỗi / timeout → tự động chuyển sang OpenAI gpt-4o-mini (1 batch JSON
 *    duy nhất cho cả lô, bỏ qua Google trong 2 phút để phản hồi cực nhanh, không bao giờ đứng chữ).
 */
@Service
public class TranslateService {
  private static final Logger log = LoggerFactory.getLogger(TranslateService.class);
  private static final int MAX_CACHE_SIZE = 15_000;
  private static final int MAX_BATCH_SIZE = 40;
  private static final int MAX_TEXT_LENGTH = 2_000;
  private static final long GOOGLE_COOLDOWN_MS = 120_000L;
  private static final String OPENAI_TRANSLATE_MODEL = "gpt-4o-mini";
  private static final URI GOOGLE_POST_URI =
      URI.create("https://translate.googleapis.com/translate_a/single?client=gtx&sl=vi&tl=en&dt=t");

  private final ObjectMapper objectMapper;
  private final OpenAiProperties openAi;
  private final HttpClient httpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
  private final ExecutorService pool = Executors.newFixedThreadPool(6);
  private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
  private volatile long googleBlockedUntilMs = 0L;

  public TranslateService(ObjectMapper objectMapper, OpenAiProperties openAi) {
    this.objectMapper = objectMapper;
    this.openAi = openAi;
  }

  public Map<String, String> translateBatchViToEn(List<String> rawTexts) {
    Map<String, String> result = new LinkedHashMap<>();
    if (rawTexts == null || rawTexts.isEmpty()) {
      return result;
    }

    List<String> pending = new ArrayList<>();
    for (String item : rawTexts) {
      if (item == null) continue;
      String key = item.trim();
      if (key.isEmpty() || key.length() > MAX_TEXT_LENGTH) continue;
      if (result.containsKey(key) || pending.contains(key)) continue;

      String cached = cache.get(key);
      if (cached != null) {
        result.put(key, cached);
      } else if (pending.size() < MAX_BATCH_SIZE) {
        pending.add(key);
      }
    }

    if (pending.isEmpty()) {
      return result;
    }

    if (cache.size() > MAX_CACHE_SIZE) {
      cache.clear();
    }

    List<String> fallbackForOpenAi = new ArrayList<>();
    boolean tryGoogle = System.currentTimeMillis() >= googleBlockedUntilMs;

    if (tryGoogle) {
      List<CompletableFuture<String[]>> futures =
          pending.stream()
              .map(
                  text ->
                      CompletableFuture.supplyAsync(
                          () -> new String[] {text, translateWithGooglePost(text)}, pool))
              .toList();

      for (int i = 0; i < futures.size(); i++) {
        String sourceText = pending.get(i);
        try {
          String[] pair = futures.get(i).join();
          String translated = pair[1];
          if (translated != null && !translated.isBlank()) {
            cache.put(sourceText, translated);
            result.put(sourceText, translated);
          } else {
            fallbackForOpenAi.add(sourceText);
          }
        } catch (Exception ex) {
          log.debug("Google translate item failed: {}", ex.getMessage());
          fallbackForOpenAi.add(sourceText);
        }
      }
    } else {
      fallbackForOpenAi.addAll(pending);
    }

    if (!fallbackForOpenAi.isEmpty() && openAi.configured()) {
      Map<String, String> openAiResults = translateBatchWithOpenAi(fallbackForOpenAi);
      openAiResults.forEach(
          (src, dst) -> {
            if (dst != null && !dst.isBlank()) {
              cache.put(src, dst);
              result.put(src, dst);
            }
          });
    }

    return result;
  }

  /** Google Translate POST: gửi 1 request duy nhất cho cả đoạn nhiều dòng, giữ nguyên \n\n. */
  private String translateWithGooglePost(String text) {
    if (System.currentTimeMillis() < googleBlockedUntilMs) {
      return null;
    }
    try {
      String formBody = "q=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
      HttpRequest request =
          HttpRequest.newBuilder(GOOGLE_POST_URI)
              .timeout(Duration.ofSeconds(5))
              .header("User-Agent", "Mozilla/5.0")
              .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
              .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
              .build();
      HttpResponse<String> response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() == 429) {
        googleBlockedUntilMs = System.currentTimeMillis() + GOOGLE_COOLDOWN_MS;
        log.info("Google Translate rate-limited (429), switching to OpenAI fallback for 2m");
        return null;
      }
      if (response.statusCode() != 200 || response.body() == null) {
        log.debug("Google Translate HTTP {} for length {}", response.statusCode(), text.length());
        return null;
      }
      JsonNode root = objectMapper.readTree(response.body());
      JsonNode sentences = root.get(0);
      if (sentences == null || !sentences.isArray()) {
        return null;
      }
      StringBuilder sb = new StringBuilder();
      for (JsonNode sentence : sentences) {
        if (sentence != null && sentence.isArray() && sentence.size() > 0) {
          String part = sentence.get(0).asText("");
          if (!part.isEmpty()) {
            sb.append(part);
          }
        }
      }
      String translated = sb.toString().trim();
      return translated.isEmpty() ? null : translated;
    } catch (Exception ex) {
      log.debug("Google Translate failed: {}", ex.getMessage());
      return null;
    }
  }

  /** Dịch cả lô bằng 1 request OpenAI gpt-4o-mini (JSON object), giữ nguyên ngắt đoạn \n\n. */
  private Map<String, String> translateBatchWithOpenAi(List<String> texts) {
    Map<String, String> out = new LinkedHashMap<>();
    try {
      String baseUrl = openAi.resolvedBaseUrl();
      if (baseUrl.endsWith("/")) {
        baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
      }
      URI uri = URI.create(baseUrl + "/chat/completions");

      String userPayload = objectMapper.writeValueAsString(Map.of("texts", texts));
      Map<String, Object> body =
          Map.of(
              "model",
              OPENAI_TRANSLATE_MODEL,
              "temperature",
              0.1,
              "response_format",
              Map.of("type", "json_object"),
              "messages",
              List.of(
                  Map.of(
                      "role",
                      "system",
                      "content",
                      "Translate every Vietnamese string in the input JSON array `texts` into natural, concise English for a Vietnam travel app. Preserve paragraph breaks (`\\n\\n`), numbers, currencies (đ/VND), and proper place names (romanize Vietnamese proper names without diacritics). Return ONLY a JSON object: {\"translations\": [\"...\", ...]} with the exact same array length and order."),
                  Map.of("role", "user", "content", userPayload)));

      String jsonBody = objectMapper.writeValueAsString(body);
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(15))
              .header("Authorization", "Bearer " + openAi.apiKey().trim())
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
              .build();

      HttpResponse<String> response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() != 200 || response.body() == null) {
        log.warn("OpenAI translate fallback HTTP {}", response.statusCode());
        return out;
      }

      JsonNode root = objectMapper.readTree(response.body());
      String content = root.path("choices").path(0).path("message").path("content").asText("");
      if (content.isBlank()) {
        return out;
      }
      JsonNode parsed = objectMapper.readTree(content);
      JsonNode arr = parsed.path("translations");
      if (!arr.isArray()) {
        return out;
      }
      int count = Math.min(texts.size(), arr.size());
      for (int i = 0; i < count; i++) {
        String translated = arr.get(i).asText("").trim();
        if (!translated.isEmpty()) {
          out.put(texts.get(i), translated);
        }
      }
    } catch (Exception ex) {
      log.warn("OpenAI translate fallback failed: {}", ex.getMessage());
    }
    return out;
  }
}
