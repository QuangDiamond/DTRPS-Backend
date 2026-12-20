package com.dtrps.modules.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;

/** DTOs for the generic, admin-managed option groups (companion, budget, pace, dining style...). */
public final class FormOptionDtos {
  private FormOptionDtos() {}

  /** What travelers see: the option's code, label, icon and group-specific extra fields. */
  public record FormOptionResponse(
      String code, String label, String icon, Map<String, Object> extra,
      RecommendationOptionConfig recommendationConfig) {}

  /** What the admin list screen shows: everything, inactive options included. */
  public record AdminFormOption(
      Long id,
      String code,
      String label,
      String icon,
      Map<String, Object> extra,
      RecommendationOptionConfig recommendationConfig,
      int sortOrder,
      boolean active) {}

  /** {@code code} is fixed once created, so it is ignored on update. */
  public record AdminFormOptionRequest(
      @Size(min = 1, max = 50, message = "Mã tuỳ chọn phải có từ 1 đến 50 ký tự")
          @Pattern(
              regexp = "^[a-zA-Z0-9_]+$",
              message = "Mã tuỳ chọn chỉ gồm chữ, số và dấu gạch dưới")
          String code,
      @NotBlank(message = "Vui lòng nhập nhãn hiển thị")
          @Size(max = 150, message = "Nhãn tối đa 150 ký tự")
          String label,
      @Size(max = 50, message = "Tên icon tối đa 50 ký tự") String icon,
      Map<String, Object> extra,
      @Valid RecommendationOptionConfig recommendationConfig,
      int sortOrder) {}

  public record FormOptionStatusRequest(boolean active) {}

  /** One manageable group, for the admin screen's group switcher. */
  public record GroupResponse(String code, String label) {}
}
