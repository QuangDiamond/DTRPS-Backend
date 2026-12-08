package com.dtrps.modules.itinerary.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class TravelPlanDtos {

    private TravelPlanDtos() {}

    /** Các trường chung của tạo và sửa kế hoạch, để service dùng một hàm gán dữ liệu. */
    public interface PlanFields {
        String title();

        String destination();

        LocalDate startDate();

        LocalDate endDate();

        BigDecimal budget();

        String currency();

        Integer groupSize();

        String description();

        List<String> categoryCodes();

        String travelPace();

        List<String> experiencePreferences();

        TripRecommendationOptions recommendationOptions();
    }

    public record CreateRequest(
            @NotBlank(message = "Tên kế hoạch không được để trống") @Size(max = 255) String title,
            @NotBlank(message = "Điểm đến không được để trống") @Size(max = 255) String destination,
            @NotNull(message = "Ngày bắt đầu không được để trống") LocalDate startDate,
            @NotNull(message = "Ngày kết thúc không được để trống") LocalDate endDate,
            @DecimalMin("0.00") @Digits(integer = 13, fraction = 2) BigDecimal budget,
            @Pattern(regexp = "[A-Za-z]{3}") String currency,
            @Positive @Max(20) Integer groupSize,
            String description,

            // Sở thích của chuyến: mã loại hình con trong place_categories,
            // giống sở thích của người dùng (users/me/preferences)
            @Size(max = 50) List<@NotBlank @Size(max = 50) String> categoryCodes,
            @Pattern(regexp = "RELAXED|BALANCED|PACKED", message = "Nhịp độ không hợp lệ")
            String travelPace,
            @Size(max = 22) List<@NotBlank @Size(max = 50) String> experiencePreferences,
            @Valid TripRecommendationOptions recommendationOptions)
            implements PlanFields {

        // Giữ tương thích các lời gọi constructor cũ (bao gồm unit test).
        public CreateRequest(String title, String destination, LocalDate startDate, LocalDate endDate,
                BigDecimal budget, String currency, Integer groupSize, String description,
                List<String> categoryCodes, String travelPace, List<String> experiencePreferences) {
            this(title, destination, startDate, endDate, budget, currency, groupSize, description,
                    categoryCodes, travelPace, experiencePreferences, null);
        }

        public CreateRequest(
                String title, String destination, LocalDate startDate, LocalDate endDate,
                BigDecimal budget, String currency, Integer groupSize, String description,
                List<String> categoryCodes, String travelPace) {
            this(title, destination, startDate, endDate, budget, currency, groupSize,
                    description, categoryCodes, travelPace, null, null);
        }
    }

    /** Sửa toàn bộ kế hoạch (PUT): gửi đủ các trường như khi tạo. */
    public record UpdateRequest(
            @NotBlank(message = "Tên kế hoạch không được để trống") @Size(max = 255) String title,
            @NotBlank(message = "Điểm đến không được để trống") @Size(max = 255) String destination,
            @NotNull(message = "Ngày bắt đầu không được để trống") LocalDate startDate,
            @NotNull(message = "Ngày kết thúc không được để trống") LocalDate endDate,
            @DecimalMin("0.00") @Digits(integer = 13, fraction = 2) BigDecimal budget,
            @Pattern(regexp = "[A-Za-z]{3}") String currency,
            @Positive @Max(20) Integer groupSize,
            String description,
            @Size(max = 50) List<@NotBlank @Size(max = 50) String> categoryCodes,
            @Pattern(regexp = "RELAXED|BALANCED|PACKED", message = "Nhịp độ không hợp lệ")
            String travelPace,
            @Size(max = 22) List<@NotBlank @Size(max = 50) String> experiencePreferences,
            @Valid TripRecommendationOptions recommendationOptions)
            implements PlanFields {

        // Giữ tương thích các lời gọi constructor cũ (bao gồm unit test).
        public UpdateRequest(String title, String destination, LocalDate startDate, LocalDate endDate,
                BigDecimal budget, String currency, Integer groupSize, String description,
                List<String> categoryCodes, String travelPace, List<String> experiencePreferences) {
            this(title, destination, startDate, endDate, budget, currency, groupSize, description,
                    categoryCodes, travelPace, experiencePreferences, null);
        }

        public UpdateRequest(
                String title, String destination, LocalDate startDate, LocalDate endDate,
                BigDecimal budget, String currency, Integer groupSize, String description,
                List<String> categoryCodes, String travelPace) {
            this(title, destination, startDate, endDate, budget, currency, groupSize,
                    description, categoryCodes, travelPace, null, null);
        }
    }

    public record ChangeStatusRequest(
            @NotBlank(message = "Trạng thái không được để trống")
            @Pattern(
                    regexp = "DRAFT|PLANNED|IN_PROGRESS|COMPLETED|CANCELLED",
                    message = "Trạng thái không hợp lệ")
            String status) {}

    public record PlanResponse(
            Long planId,
            Long userId,
            String title,
            String destination,
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal budget,
            String currency,
            Integer groupSize,
            String description,
            List<String> categoryCodes,
            String travelPace,
            String status,

            // Các trạng thái được phép chuyển tới, để client hiện đúng nút
            List<String> allowedNextStatuses,
            Instant createdAt,
            Instant updatedAt,
            List<String> experiencePreferences,

            // Tổng chi phí Backend tính từ lịch trình ACTIVE (tổng estimated_cost các hoạt động);
            // null nếu kế hoạch chưa có lịch trình. Khác với budget (ngân sách người dùng tự nhập).
            BigDecimal estimatedCost,
            TripRecommendationOptions recommendationOptions,

            // Ảnh bìa của tối đa 5 địa điểm đã chọn (ưu tiên cao nhất trước), để FE hiện dải ảnh
            // tự chuyển. Rỗng nếu kế hoạch chưa chọn địa điểm nào có ảnh.
            List<String> coverImageUrls) {}
}
