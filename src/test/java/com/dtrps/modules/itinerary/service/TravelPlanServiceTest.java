package com.dtrps.modules.itinerary.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.TravelPlanDtos;
import com.dtrps.modules.itinerary.entity.TravelPlan;
import com.dtrps.modules.itinerary.repository.ItineraryItemRepository;
import com.dtrps.modules.itinerary.repository.ItineraryRepository;
import com.dtrps.modules.itinerary.repository.ItinerarySummaryRepository;
import com.dtrps.modules.itinerary.repository.PlanInterestRepository;
import com.dtrps.modules.itinerary.repository.PlanPlaceRepository;
import com.dtrps.modules.itinerary.repository.TravelPlanRepository;
import com.dtrps.modules.itinerary.repository.TripDayProgressRepository;
import com.dtrps.modules.itinerary.repository.TripProgressRepository;
import com.dtrps.modules.poi.entity.PlaceCategory;
import com.dtrps.modules.poi.repository.PlaceCategoryRepository;
import com.dtrps.modules.poi.repository.PlaceImageRepository;
import com.dtrps.modules.poi.repository.PlacePriceRepository;
import com.dtrps.modules.user.entity.User;
import com.dtrps.modules.user.repository.UserRepository;
import com.dtrps.modules.weather.service.WeatherNotificationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class TravelPlanServiceTest {

  private static final Long OWNER_ID = 10L;
  private static final Long OTHER_ID = 99L;
  private static final Long PLAN_ID = 5L;
  private static final LocalDate START = LocalDate.of(2026, 12, 1);
  private static final LocalDate END = LocalDate.of(2026, 12, 3);

  @Mock private TravelPlanRepository planRepository;
  @Mock private PlanInterestRepository planInterestRepository;
  @Mock private ItineraryRepository itineraryRepository;
  @Mock private ItineraryItemRepository itineraryItemRepository;
  @Mock private ItinerarySummaryRepository itinerarySummaryRepository;
  @Mock private PlanPlaceRepository planPlaceRepository;
  @Mock private PlacePriceRepository placePriceRepository;
  @Mock private PlaceImageRepository placeImageRepository;
  @Mock private TripDayProgressRepository tripDayProgressRepository;
  @Mock private TripProgressRepository tripProgressRepository;
  @Mock private UserRepository userRepository;
  @Mock private PlaceCategoryRepository categoryRepository;
  @Mock private WeatherNotificationService weatherNotificationService;
  @Mock private com.dtrps.modules.poi.repository.ProvinceRepository provinceRepository;

  private TravelPlanService service;
  private User owner;

  @BeforeEach
  void setUp() {
    service =
        new TravelPlanService(
            planRepository,
            planInterestRepository,
            itineraryRepository,
            itineraryItemRepository,
            itinerarySummaryRepository,
            planPlaceRepository,
            placePriceRepository,
            placeImageRepository,
            tripDayProgressRepository,
            tripProgressRepository,
            userRepository,
            categoryRepository,
            weatherNotificationService,
            provinceRepository);
    owner = new User();
    owner.setUserId(OWNER_ID);
  }

  // ------------------------------------------------------------ dữ liệu mẫu

  private TravelPlan plan(String status) {
    TravelPlan plan = new TravelPlan();
    plan.setPlanId(PLAN_ID);
    plan.setUser(owner);
    plan.setTitle("Đà Lạt cuối năm");
    plan.setDestination("Đà Lạt");
    plan.setStartDate(START);
    plan.setEndDate(END);
    plan.setStatus(status);
    plan.setCategoryCodes(new ArrayList<>());
    return plan;
  }

  private void givenOwnedPlan(TravelPlan plan) {
    when(planRepository.lockById(PLAN_ID)).thenReturn(Optional.of(plan));
  }

  /** Loại hình con ACTIVE có nhóm cha ACTIVE: những mã được chọn làm sở thích của chuyến. */
  private void givenActiveCategories(String... codes) {
    PlaceCategory parent = new PlaceCategory();
    parent.setCode("attraction");
    parent.setStatus("ACTIVE");
    List<PlaceCategory> children = new ArrayList<>();
    for (String code : codes) {
      PlaceCategory child = new PlaceCategory();
      child.setCode(code);
      child.setStatus("ACTIVE");
      child.setParent(parent);
      children.add(child);
    }
    when(categoryRepository.findByStatusOrderByCategoryIdAsc("ACTIVE")).thenReturn(children);
  }

  private static TravelPlanDtos.CreateRequest createRequest(List<String> categoryCodes) {
    return new TravelPlanDtos.CreateRequest(
        "  Đà Lạt cuối năm  ",
        " Đà Lạt ",
        START,
        END,
        new BigDecimal("5000000"),
        "vnd",
        2,
        "Đi cùng bạn",
        categoryCodes,
        null);
  }

  private static TravelPlanDtos.UpdateRequest updateRequest(
      String destination, LocalDate start, LocalDate end, List<String> categoryCodes) {
    return updateRequest("Tên mới", destination, start, end, categoryCodes);
  }

  private static TravelPlanDtos.UpdateRequest updateRequest(
      String title, String destination, LocalDate start, LocalDate end, List<String> categoryCodes) {
    return new TravelPlanDtos.UpdateRequest(
        title, destination, start, end, null, null, null, null, categoryCodes, "PACKED");
  }

  private static void assertApiError(Throwable thrown, HttpStatus status, String message) {
    assertThat(thrown).isInstanceOf(ApiException.class).hasMessageContaining(message);
    assertThat(((ApiException) thrown).getStatus()).isEqualTo(status);
  }

  // ------------------------------------------------------------ tạo

  @Nested
  @DisplayName("Tạo kế hoạch")
  class Create {

    @Test
    @DisplayName("Lưu kế hoạch DRAFT, sở thích lưu vào categoryCodes")
    void createsDraftWithCategories() {
      when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));
      givenActiveCategories("beach", "nightMarket");
      when(planRepository.saveAndFlush(any()))
          .thenAnswer(
              inv -> {
                TravelPlan p = inv.getArgument(0);
                p.setPlanId(PLAN_ID);
                return p;
              });

      TravelPlanDtos.PlanResponse response =
          service.create(OWNER_ID, createRequest(List.of("nightMarket", "beach")));

      assertThat(response.status()).isEqualTo("DRAFT");
      assertThat(response.title()).isEqualTo("Đà Lạt cuối năm");
      assertThat(response.destination()).isEqualTo("Đà Lạt");
      assertThat(response.currency()).isEqualTo("VND");
      assertThat(response.travelPace()).isEqualTo("BALANCED");
      assertThat(response.categoryCodes()).containsExactly("nightMarket", "beach");
      assertThat(response.allowedNextStatuses()).containsExactly("PLANNED", "CANCELLED");
      verifyNoInteractions(planInterestRepository);
    }

    @Test
    @DisplayName("Sở thích không phải loại hình con ACTIVE thì báo lỗi và không lưu gì")
    void rejectsUnknownCategory() {
      when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));
      givenActiveCategories("beach");

      Throwable thrown =
          catchThrowable(() -> service.create(OWNER_ID, createRequest(List.of("beach", "ghost"))));

      assertApiError(thrown, HttpStatus.BAD_REQUEST, "Danh mục trải nghiệm không hợp lệ: ghost");
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Sở thích bị trùng thì báo lỗi")
    void rejectsDuplicateCategory() {
      when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));

      Throwable thrown =
          catchThrowable(() -> service.create(OWNER_ID, createRequest(List.of("beach", "beach"))));

      assertApiError(thrown, HttpStatus.BAD_REQUEST, "Danh mục trải nghiệm bị trùng: beach");
      verifyNoInteractions(categoryRepository);
    }

    @Test
    @DisplayName("Ngày về trước ngày đi thì báo lỗi")
    void rejectsEndBeforeStart() {
      when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));
      TravelPlanDtos.CreateRequest bad =
          new TravelPlanDtos.CreateRequest(
              "A", "B", END, START, null, null, null, null, null, null);

      Throwable thrown = catchThrowable(() -> service.create(OWNER_ID, bad));

      assertApiError(thrown, HttpStatus.BAD_REQUEST, TravelPlanService.INVALID_DATES);
    }

    @Test
    @DisplayName("UTC083 Chuyến đi 61 ngày → 400, hệ thống chỉ hỗ trợ chuyến 1–60 ngày")
    void rejectsTripLongerThan60Days() {
      when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));
      TravelPlanDtos.CreateRequest tooLong =
          new TravelPlanDtos.CreateRequest(
              "A", "B", START, START.plusDays(60), null, null, null, null, null, null);

      Throwable thrown = catchThrowable(() -> service.create(OWNER_ID, tooLong));

      assertThat(thrown).isInstanceOf(ApiException.class);
      assertThat(((ApiException) thrown).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
      verify(planRepository, never()).saveAndFlush(any());
    }
  }

  // ------------------------------------------------------------ xem

  @Nested
  @DisplayName("Xem kế hoạch")
  class Read {

    @Test
    @DisplayName("Kế hoạch của người khác trả 404")
    void otherUsersPlanIsNotFound() {
      when(planRepository.findByPlanIdAndUserUserId(PLAN_ID, OTHER_ID))
          .thenReturn(Optional.empty());

      Throwable thrown = catchThrowable(() -> service.getById(OTHER_ID, PLAN_ID));

      assertApiError(thrown, HttpStatus.NOT_FOUND, TravelPlanService.PLAN_NOT_FOUND);
    }

    @Test
    @DisplayName("Danh sách chỉ gồm kế hoạch của mình, giữ thứ tự từ repository")
    void listsOwnPlans() {
      TravelPlan first = plan("DRAFT");
      TravelPlan second = plan("PLANNED");
      second.setPlanId(6L);
      when(planRepository.findByUserUserIdOrderByCreatedAtDesc(OWNER_ID))
          .thenReturn(List.of(first, second));

      List<TravelPlanDtos.PlanResponse> plans = service.getMyPlans(OWNER_ID);

      assertThat(plans)
          .extracting(TravelPlanDtos.PlanResponse::planId)
          .containsExactly(PLAN_ID, 6L);
      assertThat(plans.get(1).allowedNextStatuses()).containsExactly("CANCELLED");
    }
  }

  // ------------------------------------------------------------ sửa

  @Nested
  @DisplayName("Sửa kế hoạch")
  class Update {

    @Test
    @DisplayName("Sửa được khi PLANNED và thay toàn bộ sở thích")
    void updatesAndReplacesCategories() {
      TravelPlan planned = plan("PLANNED");
      planned.setCategoryCodes(new ArrayList<>(List.of("beach")));
      givenOwnedPlan(planned);
      givenActiveCategories("beach", "heritage");
      when(planRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

      TravelPlanDtos.PlanResponse response =
          service.update(
              OWNER_ID, PLAN_ID, updateRequest("Đà Lạt", START, END, List.of("heritage")));

      assertThat(response.title()).isEqualTo("Tên mới");
      assertThat(response.travelPace()).isEqualTo("PACKED");
      assertThat(response.status()).isEqualTo("PLANNED");
      assertThat(response.categoryCodes()).containsExactly("heritage");
      verifyNoInteractions(planInterestRepository);
    }

    @Test
    @DisplayName("UTC084 Admin đã tắt loại hình 'beach'; kế hoạch cũ có 'beach' vẫn phải sửa được")
    void keepsCategoryTurnedOffByAdminOnExistingPlan() {
      TravelPlan planned = plan("PLANNED");
      planned.setCategoryCodes(new ArrayList<>(List.of("beach")));
      givenOwnedPlan(planned);
      givenActiveCategories("heritage"); // "beach" đã bị admin chuyển INACTIVE
      org.mockito.Mockito.lenient()
          .when(planRepository.saveAndFlush(any()))
          .thenAnswer(inv -> inv.getArgument(0));

      Throwable thrown =
          catchThrowable(
              () ->
                  service.update(
                      OWNER_ID, PLAN_ID, updateRequest("Đà Lạt", START, END, List.of("beach"))));

      assertThat(thrown).isNull();
    }

    @Test
    @DisplayName("Không sửa được khi chuyến đi đã bắt đầu, kết thúc hoặc bị hủy")
    void rejectsWhenNotEditable() {
      for (String status : List.of("IN_PROGRESS", "COMPLETED", "CANCELLED")) {
        givenOwnedPlan(plan(status));

        Throwable thrown =
            catchThrowable(
                () -> service.update(OWNER_ID, PLAN_ID, updateRequest("Đà Lạt", START, END, null)));

        assertApiError(thrown, HttpStatus.CONFLICT, TravelPlanService.NOT_EDITABLE);
      }
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Đã có lịch trình thì không cho đổi điểm đến")
    void rejectsDestinationChangeWhenItineraryExists() {
      givenOwnedPlan(plan("PLANNED"));
      when(itineraryRepository.existsByPlanPlanId(PLAN_ID)).thenReturn(true);

      Throwable thrown =
          catchThrowable(
              () ->
                  service.update(
                      OWNER_ID, PLAN_ID, updateRequest("Nha Trang", START, END, null)));

      assertApiError(thrown, HttpStatus.CONFLICT, TravelPlanService.ITINERARY_LOCKS_TRIP);
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Đã có lịch trình thì không cho đổi tên")
    void rejectsTitleChangeWhenItineraryExists() {
      givenOwnedPlan(plan("PLANNED"));
      when(itineraryRepository.existsByPlanPlanId(PLAN_ID)).thenReturn(true);

      // Tên mặc định của helper ("Tên mới") khác tên gốc ("Đà Lạt cuối năm") của plan.
      Throwable thrown =
          catchThrowable(
              () -> service.update(OWNER_ID, PLAN_ID, updateRequest("Đà Lạt", START, END, null)));

      assertApiError(thrown, HttpStatus.CONFLICT, TravelPlanService.ITINERARY_LOCKS_TITLE);
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Đã có lịch trình vẫn đổi được ngày nếu không cắt mất hoạt động đã có")
    void allowsDateChangeWhenItineraryExistsAndNothingCutOff() {
      givenOwnedPlan(plan("PLANNED"));
      when(itineraryRepository.existsByPlanPlanId(PLAN_ID)).thenReturn(true);
      when(planRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

      // Dời cả 2 mốc, giữ nguyên số ngày — không đụng tới hoạt động đã có.
      service.update(
          OWNER_ID,
          PLAN_ID,
          updateRequest("Đà Lạt cuối năm", "Đà Lạt", START.plusDays(1), END.plusDays(1), null));

      verify(itineraryItemRepository, never()).countItemsBeyondDay(anyLong(), anyInt());
      verify(planRepository).saveAndFlush(any());
    }

    @Test
    @DisplayName("Rút ngắn ngày mà ngày bị cắt đã có hoạt động thì bị chặn")
    void rejectsDateShrinkWhenActivitiesBeyondNewRange() {
      givenOwnedPlan(plan("PLANNED"));
      when(itineraryRepository.existsByPlanPlanId(PLAN_ID)).thenReturn(true);
      // Kế hoạch gốc 3 ngày (START..END), rút còn 1 ngày: ngày 2-3 còn hoạt động.
      when(itineraryItemRepository.countItemsBeyondDay(PLAN_ID, 1)).thenReturn(2L);

      Throwable thrown =
          catchThrowable(
              () ->
                  service.update(
                      OWNER_ID,
                      PLAN_ID,
                      updateRequest("Đà Lạt cuối năm", "Đà Lạt", START, START, null)));

      assertApiError(thrown, HttpStatus.CONFLICT, TravelPlanService.ITINERARY_SHRINK_HAS_ACTIVITIES);
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Rút ngắn ngày nhưng không có hoạt động nào bị cắt thì vẫn lưu được")
    void allowsDateShrinkWhenNothingBeyondNewRange() {
      givenOwnedPlan(plan("PLANNED"));
      when(itineraryRepository.existsByPlanPlanId(PLAN_ID)).thenReturn(true);
      when(itineraryItemRepository.countItemsBeyondDay(PLAN_ID, 1)).thenReturn(0L);
      when(planRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

      service.update(
          OWNER_ID, PLAN_ID, updateRequest("Đà Lạt cuối năm", "Đà Lạt", START, START, null));

      verify(planRepository).saveAndFlush(any());
    }

    @Test
    @DisplayName("Đã có lịch trình vẫn sửa được các trường khác")
    void allowsOtherFieldsWhenItineraryExists() {
      givenOwnedPlan(plan("PLANNED"));
      when(planRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

      // Tên, điểm đến (dù có khoảng trắng thừa) và ngày đều không đổi.
      service.update(
          OWNER_ID, PLAN_ID, updateRequest("Đà Lạt cuối năm", " Đà Lạt ", START, END, null));

      verify(itineraryRepository, never()).existsByPlanPlanId(anyLong());
      verify(planRepository).saveAndFlush(any());
    }

    @Test
    @DisplayName("Người khác không sửa được")
    void otherUserCannotUpdate() {
      givenOwnedPlan(plan("PLANNED"));

      Throwable thrown =
          catchThrowable(
              () -> service.update(OTHER_ID, PLAN_ID, updateRequest("X", START, END, null)));

      assertApiError(thrown, HttpStatus.NOT_FOUND, TravelPlanService.PLAN_NOT_FOUND);
    }
  }

  // ------------------------------------------------------------ xóa

  @Nested
  @DisplayName("Xóa kế hoạch")
  class Delete {

    @Test
    @DisplayName("Xóa dữ liệu con theo thứ tự rồi mới xóa kế hoạch")
    void deletesChildrenFirst() {
      givenOwnedPlan(plan("PLANNED"));

      service.delete(OWNER_ID, PLAN_ID);

      InOrder order = inOrder(planRepository, planInterestRepository, tripDayProgressRepository);
      order.verify(planRepository).deleteActivityProgressByPlanId(PLAN_ID);
      order.verify(tripDayProgressRepository).deleteByPlanId(PLAN_ID);
      order.verify(planRepository).deleteTripProgressByPlanId(PLAN_ID);
      order.verify(planRepository).deleteItinerarySharesByPlanId(PLAN_ID);
      order.verify(planRepository).deleteItineraryItemsByPlanId(PLAN_ID);
      order.verify(planRepository).deleteItineraryDaysByPlanId(PLAN_ID);
      order.verify(planRepository).deleteItinerariesByPlanId(PLAN_ID);
      order.verify(planRepository).deletePlanPlacesByPlanId(PLAN_ID);
      order.verify(planInterestRepository).deleteByPlanId(PLAN_ID);
      order.verify(planRepository).deleteTripFeedbackByPlanId(PLAN_ID);
      order.verify(planRepository).deletePlanById(PLAN_ID);
    }

    @Test
    @DisplayName("Không xóa khi chuyến đi đang diễn ra")
    void rejectsInProgress() {
      givenOwnedPlan(plan("IN_PROGRESS"));

      Throwable thrown = catchThrowable(() -> service.delete(OWNER_ID, PLAN_ID));

      assertApiError(thrown, HttpStatus.CONFLICT, TravelPlanService.NOT_DELETABLE);
      verify(planRepository, never()).deletePlanById(anyLong());
    }

    @Test
    @DisplayName("Người khác không xóa được")
    void otherUserCannotDelete() {
      givenOwnedPlan(plan("PLANNED"));

      Throwable thrown = catchThrowable(() -> service.delete(OTHER_ID, PLAN_ID));

      assertApiError(thrown, HttpStatus.NOT_FOUND, TravelPlanService.PLAN_NOT_FOUND);
      verify(planRepository, never()).deletePlanById(anyLong());
    }
  }

  // ------------------------------------------------------------ đổi trạng thái

  @Nested
  @DisplayName("Đổi trạng thái")
  class ChangeStatus {

    @Test
    @DisplayName("Đi đúng thứ tự DRAFT -> PLANNED")
    void movesForward() {
      TravelPlan draft = plan("DRAFT");
      givenOwnedPlan(draft);
      when(planRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

      TravelPlanDtos.PlanResponse response = service.changeStatus(OWNER_ID, PLAN_ID, "PLANNED");

      assertThat(draft.getStatus()).isEqualTo("PLANNED");
      assertThat(response.status()).isEqualTo("PLANNED");
      assertThat(response.allowedNextStatuses()).containsExactly("CANCELLED");
    }

    @Test
    @DisplayName("Không hủy qua API đổi trạng thái khi đang diễn ra")
    void rejectsCancelWhileInProgress() {
      givenOwnedPlan(plan("IN_PROGRESS"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "CANCELLED"));

      assertApiError(thrown, HttpStatus.CONFLICT, "Chuyến đi đang diễn ra, không thể hủy");
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Không cho đi ngược")
    void rejectsBackwards() {
      givenOwnedPlan(plan("IN_PROGRESS"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "PLANNED"));

      assertApiError(
          thrown,
          HttpStatus.CONFLICT,
          "Không thể chuyển kế hoạch từ Đang diễn ra sang Đã lên kế hoạch");
      verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("Không cho nhảy cóc")
    void rejectsSkipping() {
      givenOwnedPlan(plan("DRAFT"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "COMPLETED"));

      assertApiError(thrown, HttpStatus.CONFLICT, "Chỉ được chuyển sang: Đã lên kế hoạch, Đã hủy");
    }

    @Test
    @DisplayName("Không hủy được kế hoạch đã hoàn thành")
    void rejectsCancelAfterCompleted() {
      givenOwnedPlan(plan("COMPLETED"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "CANCELLED"));

      assertApiError(thrown, HttpStatus.CONFLICT, "không thể đổi trạng thái nữa");
    }

    @Test
    @DisplayName("Chuyển sang chính nó thì báo đã ở trạng thái đó")
    void rejectsSameStatus() {
      givenOwnedPlan(plan("PLANNED"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "PLANNED"));

      assertApiError(thrown, HttpStatus.CONFLICT, "Kế hoạch đã ở trạng thái Đã lên kế hoạch");
    }

    @Test
    @DisplayName("Trạng thái lạ trả 400")
    void rejectsUnknownStatus() {
      givenOwnedPlan(plan("DRAFT"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OWNER_ID, PLAN_ID, "ARCHIVED"));

      assertApiError(thrown, HttpStatus.BAD_REQUEST, "Trạng thái không hợp lệ");
    }

    @Test
    @DisplayName("Người khác không đổi được")
    void otherUserCannotChange() {
      givenOwnedPlan(plan("PLANNED"));

      Throwable thrown = catchThrowable(() -> service.changeStatus(OTHER_ID, PLAN_ID, "PLANNED"));

      assertApiError(thrown, HttpStatus.NOT_FOUND, TravelPlanService.PLAN_NOT_FOUND);
    }
  }
}
