package com.dtrps.modules.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;

/** DTOs for the "personalization" preference questions (purpose, style, experience, memory...). */
public final class PreferenceQuestionDtos {
  private PreferenceQuestionDtos() {}

  public record QuestionOptionResponse(String code, String emoji, String label,
      RecommendationOptionConfig recommendationConfig) {}

  public record QuestionResponse(
      String code,
      String icon,
      String title,
      String subtitle,
      List<QuestionOptionResponse> options) {}

  public record AdminQuestionOption(
      Long id, String code, String emoji, String label, int sortOrder, boolean active,
      RecommendationOptionConfig recommendationConfig) {}

  public record AdminQuestion(
      Long id,
      String code,
      String icon,
      String title,
      String subtitle,
      int sortOrder,
      boolean active,
      List<AdminQuestionOption> options) {}

  public record AdminQuestionRequest(
      @Size(min = 1, max = 50, message = "Mã câu hỏi phải có từ 1 đến 50 ký tự") String code,
      @Size(max = 50, message = "Tên icon tối đa 50 ký tự") String icon,
      @NotBlank(message = "Vui lòng nhập tiêu đề câu hỏi")
          @Size(max = 200, message = "Tiêu đề tối đa 200 ký tự")
          String title,
      @Size(max = 300, message = "Mô tả tối đa 300 ký tự") String subtitle,
      int sortOrder) {}

  public record AdminQuestionOptionRequest(
      @Pattern(regexp = "^[a-zA-Z0-9_]{1,50}$", message = "Mã lựa chọn chỉ gồm chữ, số và dấu gạch dưới") String code,
      @Size(max = 10, message = "Emoji tối đa 10 ký tự") String emoji,
      @NotBlank(message = "Vui lòng nhập nhãn hiển thị")
          @Size(max = 150, message = "Nhãn tối đa 150 ký tự")
          String label,
      int sortOrder,
      @Valid RecommendationOptionConfig recommendationConfig) {}

  public record StatusRequest(boolean active) {}
}
