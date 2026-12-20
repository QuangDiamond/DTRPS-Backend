package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.dto.TripProgressDtos.*;
import com.dtrps.modules.itinerary.entity.*;
import com.dtrps.modules.itinerary.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class TripProgressService {
    private static final String NOT_STARTED = "NOT_STARTED";
    private static final String IN_PROGRESS = "IN_PROGRESS";
    private static final String COMPLETED = "COMPLETED";
    private static final String PENDING = "PENDING";
    private static final String SKIPPED = "SKIPPED";

    private final TravelPlanRepository planRepository;
    private final ItineraryRepository itineraryRepository;
    private final ItineraryDayRepository dayRepository;
    private final ItineraryItemRepository itemRepository;
    private final TripProgressRepository progressRepository;
    private final TripDayProgressRepository dayProgressRepository;
    private final ActivityProgressRepository activityProgressRepository;
    private TripReminderService tripReminderService;

    public TripProgressService(
            TravelPlanRepository planRepository,
            ItineraryRepository itineraryRepository,
            ItineraryDayRepository dayRepository,
            ItineraryItemRepository itemRepository,
            TripProgressRepository progressRepository,
            TripDayProgressRepository dayProgressRepository,
            ActivityProgressRepository activityProgressRepository) {
        this.planRepository = planRepository;
        this.itineraryRepository = itineraryRepository;
        this.dayRepository = dayRepository;
        this.itemRepository = itemRepository;
        this.progressRepository = progressRepository;
        this.dayProgressRepository = dayProgressRepository;
        this.activityProgressRepository = activityProgressRepository;
    }

    @Autowired(required = false)
    public void setTripReminderService(TripReminderService service) {
        this.tripReminderService = service;
    }

    private record Schedule(TravelPlan plan, Itinerary itinerary, List<ItineraryDay> days) {
        ItineraryDay day(Integer number) {
            if (number == null || number < 1) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Số ngày không hợp lệ");
            }
            return days.stream()
                    .filter(d -> number.equals(d.getDayNumber()))
                    .findFirst()
                    .orElseThrow(() -> notFound("Không tìm thấy ngày trong lịch trình"));
        }
    }

    private record RunningDay(Schedule schedule, ItineraryDay day,
                              TripProgress trip, TripDayProgress state) {}

    @Transactional(readOnly = true)
    public ProgressResponse getProgress(Long userId, Long planId) {
        TravelPlan plan = planRepository.findByPlanIdAndUserUserId(planId, userId)
                .orElseThrow(() -> notFound("Không tìm thấy kế hoạch du lịch"));

        Schedule schedule = activeSchedule(plan);

        TripProgress trip = progressRepository
                .findByItineraryItineraryId(schedule.itinerary().getItineraryId())
                .orElse(null);

        return toResponse(schedule, trip, dayStates(trip));
    }

    @Transactional
    public ProgressResponse startDay(Long userId, Long planId, Integer dayNumber) {
        TravelPlan plan = lockOwnedPlan(userId, planId);

        if (!TravelPlanStatus.isEditable(plan.getStatus())
                && !IN_PROGRESS.equals(plan.getStatus())) {
            throw conflict("Kế hoạch đã kết thúc hoặc bị hủy");
        }

        Schedule schedule = activeSchedule(plan);
        ItineraryDay day = schedule.day(dayNumber);

        TripProgress trip = progressRepository
                .lockByItineraryId(schedule.itinerary().getItineraryId())
                .orElse(null);

        if (trip != null && (trip.getCompletedAt() != null
                || !(NOT_STARTED.equals(trip.getStatus())
                || IN_PROGRESS.equals(trip.getStatus())))) {
            throw conflict("Chuyến đi đã kết thúc hoặc bị hủy");
        }

        Map<Long, TripDayProgress> states = dayStates(trip);

        for (ItineraryDay previous : schedule.days()) {
            if (previous.getDayNumber() < dayNumber
                    && !isDone(states.get(previous.getDayId()))) {
                throw conflict(
                        "Hãy hoàn thành Ngày "
                                + previous.getDayNumber()
                                + " trước"
                );
            }
        }

        if (trip == null) {
            trip = new TripProgress();
            trip.setItinerary(schedule.itinerary());
            trip.setStatus(NOT_STARTED);
            trip = progressRepository.saveAndFlush(trip);
        }

        TripDayProgress state = dayProgressRepository
                .lockByProgressIdAndDayId(
                        trip.getProgressId(),
                        day.getDayId()
                )
                .orElse(null);

        if (isDone(state)
                || (state != null && state.getCompletedAt() != null)) {
            throw conflict("Ngày này đã hoàn thành");
        }

        if (state != null && IN_PROGRESS.equals(state.getStatus())) {
            return toResponse(schedule, trip, states);
        }

        if (states.values().stream()
                .anyMatch(s -> IN_PROGRESS.equals(s.getStatus()))) {
            throw conflict(
                    "Hãy hoàn thành ngày đang thực hiện trước khi bắt đầu ngày khác"
            );
        }

        Instant now = Instant.now();

        if (NOT_STARTED.equals(trip.getStatus())) {
            if (dayNumber == 1) {
                shiftEarlyStart(plan);
            }

            trip.setStatus(IN_PROGRESS);
            trip.setStartedAt(now);

            progressRepository.saveAndFlush(trip);
        }

        if (state == null) {
            state = new TripDayProgress();
            state.setProgress(trip);
            state.setDay(day);
        }

        state.setStatus(IN_PROGRESS);
        state.setStartedAt(now);

        dayProgressRepository.saveAndFlush(state);

        states.put(day.getDayId(), state);

        if (TravelPlanStatus.DRAFT.equals(plan.getStatus())) {
            plan.setStatus(TravelPlanStatus.PLANNED);
        }

        plan.setStatus(TravelPlanStatus.IN_PROGRESS);

        planRepository.saveAndFlush(plan);

        return toResponse(schedule, trip, states);
    }

    @Transactional
    public ProgressResponse updateActivity(
            Long userId,
            Long planId,
            Integer dayNumber,
            Long itemId,
            UpdateActivityRequest request) {

        if (request == null
                || !(COMPLETED.equals(request.status())
                || SKIPPED.equals(request.status()))) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Trạng thái phải là COMPLETED hoặc SKIPPED"
            );
        }

        RunningDay run = lockRunningDay(
                userId,
                planId,
                dayNumber
        );

        ItineraryItem item = itemRepository.findById(itemId)
                .filter(i -> Objects.equals(
                        i.getDay().getDayId(),
                        run.day().getDayId()
                ))
                .orElseThrow(() -> notFound(
                        "Không tìm thấy hoạt động trong ngày đã chọn"
                ));

        if (!TripNavigationService.isScheduledStop(item)) {
            throw conflict(
                    "Chỉ cập nhật được hoạt động PLANNED có giờ bắt đầu và kết thúc hợp lệ"
            );
        }

        ActivityProgress activity = activityProgressRepository
                .lockByProgressIdAndItemId(
                        run.trip().getProgressId(),
                        itemId
                )
                .orElseGet(() -> {
                    ActivityProgress created = new ActivityProgress();
                    created.setProgress(run.trip());
                    created.setItem(item);
                    return created;
                });

        if (SKIPPED.equals(request.status())) {
            activity.setCompletedAt(null);
        } else if (!COMPLETED.equals(activity.getStatus())
                || activity.getCompletedAt() == null) {
            activity.setCompletedAt(Instant.now());
        }

        activity.setStatus(request.status());

        String notes = request.notes();

        activity.setNotes(
                notes == null || notes.isBlank()
                        ? null
                        : notes.trim()
        );

        activityProgressRepository.saveAndFlush(activity);

        return toResponse(
                run.schedule(),
                run.trip(),
                dayStates(run.trip())
        );
    }

    @Transactional
    public ProgressResponse completeDay(
            Long userId,
            Long planId,
            Integer dayNumber) {

        RunningDay run = lockRunningDay(
                userId,
                planId,
                dayNumber
        );

        TripProgress trip = run.trip();
        Long dayId = run.day().getDayId();

        // Một địa điểm có thể có nhiều lượt ghé.
        // Mỗi lượt phải được xử lý riêng.
        var handled = TripNavigationService.handledItemIds(
                activityProgressRepository
                        .findOrderedByProgressIdAndDayId(
                                trip.getProgressId(),
                                dayId
                        )
        );

        boolean pending = itemRepository
                .findOrderedByDayId(dayId)
                .stream()
                .filter(TripNavigationService::isScheduledStop)
                .anyMatch(item -> !handled.contains(item.getItemId()));

        if (pending) {
            throw conflict(
                    "Hãy hoàn thành hoặc bỏ qua các hoạt động đã xếp giờ trước"
            );
        }

        Instant now = Instant.now();

        run.state().setStatus(COMPLETED);
        run.state().setCompletedAt(now);

        dayProgressRepository.saveAndFlush(run.state());

        Map<Long, TripDayProgress> states = dayStates(trip);

        boolean allDone = run.schedule()
                .days()
                .stream()
                .allMatch(d -> isDone(states.get(d.getDayId())));

        if (allDone) {
            trip.setStatus(COMPLETED);
            trip.setCompletedAt(now);

            progressRepository.saveAndFlush(trip);

            TravelPlan plan = run.schedule().plan();

            plan.setStatus(TravelPlanStatus.COMPLETED);

            planRepository.saveAndFlush(plan);

            if (tripReminderService != null) {
                tripReminderService.remindTripReview(plan);
            }
        }

        return toResponse(
                run.schedule(),
                trip,
                states
        );
    }

    private TravelPlan lockOwnedPlan(
            Long userId,
            Long planId) {

        return planRepository.lockById(planId)
                .filter(p -> Objects.equals(
                        p.getUser().getUserId(),
                        userId
                ))
                .orElseThrow(() -> notFound(
                        "Không tìm thấy kế hoạch du lịch"
                ));
    }

    private Schedule activeSchedule(TravelPlan plan) {
        Itinerary itinerary = itineraryRepository
                .findFirstByPlanPlanIdAndStatusOrderByVersionNumberDesc(
                        plan.getPlanId(),
                        "ACTIVE"
                )
                .orElseThrow(() -> notFound(
                        "Kế hoạch chưa có lịch trình ACTIVE"
                ));

        return new Schedule(
                plan,
                itinerary,
                dayRepository
                        .findByItineraryItineraryIdOrderByDayNumberAsc(
                                itinerary.getItineraryId()
                        )
        );
    }

    // Mọi thao tác ghi đều khóa kế hoạch trước,
    // sau đó khóa chuyến và ngày.
    private RunningDay lockRunningDay(
            Long userId,
            Long planId,
            Integer dayNumber) {

        TravelPlan plan = lockOwnedPlan(userId, planId);

        if (!IN_PROGRESS.equals(plan.getStatus())) {
            throw conflict(
                    "Kế hoạch không ở trạng thái đang diễn ra"
            );
        }

        Schedule schedule = activeSchedule(plan);

        ItineraryDay day = schedule.day(dayNumber);

        TripProgress trip = progressRepository
                .lockByItineraryId(
                        schedule.itinerary().getItineraryId()
                )
                .orElseThrow(() -> conflict(
                        "Bạn chưa bắt đầu chuyến đi"
                ));

        if (!IN_PROGRESS.equals(trip.getStatus())
                || trip.getCompletedAt() != null) {
            throw conflict(
                    "Chuyến đi không ở trạng thái đang diễn ra"
            );
        }

        TripDayProgress state = dayProgressRepository
                .lockByProgressIdAndDayId(
                        trip.getProgressId(),
                        day.getDayId()
                )
                .orElseThrow(() -> conflict(
                        "Bạn chưa bắt đầu ngày này"
                ));

        if (!IN_PROGRESS.equals(state.getStatus())
                || state.getCompletedAt() != null) {
            throw conflict(
                    "Ngày này không ở trạng thái đang diễn ra"
            );
        }

        return new RunningDay(
                schedule,
                day,
                trip,
                state
        );
    }

    private static boolean isDone(TripDayProgress state) {
        return state != null
                && COMPLETED.equals(state.getStatus());
    }

    private Map<Long, TripDayProgress> dayStates(
            TripProgress trip) {

        Map<Long, TripDayProgress> states = new HashMap<>();

        if (trip != null) {
            for (var state : dayProgressRepository
                    .findByProgressProgressIdOrderByDayDayNumberAsc(
                            trip.getProgressId()
                    )) {

                states.put(
                        state.getDay().getDayId(),
                        state
                );
            }
        }

        return states;
    }

    private static void shiftEarlyStart(TravelPlan plan) {
        LocalDate today = LocalDate.now(
                ZoneId.of("Asia/Ho_Chi_Minh")
        );

        LocalDate start = plan.getStartDate();

        if (start != null && today.isBefore(start)) {
            LocalDate end = plan.getEndDate();

            long span = end == null
                    ? 0
                    : Math.max(
                    0,
                    ChronoUnit.DAYS.between(start, end)
            );

            plan.setStartDate(today);
            plan.setEndDate(today.plusDays(span));
        }
    }

    private ProgressResponse toResponse(
            Schedule schedule,
            TripProgress trip,
            Map<Long, TripDayProgress> states) {

        Map<Long, ActivityProgress> activities = new HashMap<>();

        if (trip != null) {
            for (var a : activityProgressRepository
                    .findOrderedByProgressId(
                            trip.getProgressId()
                    )) {

                activities.put(
                        a.getItem().getItemId(),
                        a
                );
            }
        }

        List<DayResponse> days = new ArrayList<>();

        LocalDate start = schedule.plan().getStartDate();

        for (ItineraryDay day : schedule.days()) {
            TripDayProgress state = states.get(day.getDayId());

            String status = state == null
                    ? NOT_STARTED
                    : state.getStatus();

            List<ActivityResponse> stops = new ArrayList<>();

            for (var item : itemRepository
                    .findOrderedByDayId(day.getDayId())) {

                ActivityProgress a = activities.get(
                        item.getItemId()
                );

                stops.add(
                        new ActivityResponse(
                                a == null
                                        ? null
                                        : a.getActivityProgressId(),

                                item.getItemId(),

                                item.getItemOrder(),

                                item.getPlace().getPlaceId(),

                                item.getPlace().getName(),

                                displayStatus(item, a, status),

                                a == null
                                        ? null
                                        : a.getCompletedAt(),

                                a == null
                                        ? null
                                        : a.getNotes()
                        )
                );
            }

            days.add(
                    new DayResponse(
                            state == null
                                    ? null
                                    : state.getDayProgressId(),

                            day.getDayId(),

                            day.getDayNumber(),

                            start == null
                                    ? null
                                    : start.plusDays(
                                    day.getDayNumber() - 1L
                            ),

                            day.getTitle(),

                            status,

                            state == null
                                    ? null
                                    : state.getStartedAt(),

                            state == null
                                    ? null
                                    : state.getCompletedAt(),

                            stops
                    )
            );
        }

        return new ProgressResponse(
                trip == null
                        ? null
                        : trip.getProgressId(),

                schedule.plan().getPlanId(),

                schedule.itinerary().getItineraryId(),

                trip == null
                        ? NOT_STARTED
                        : trip.getStatus(),

                trip == null
                        ? null
                        : trip.getStartedAt(),

                trip == null
                        ? null
                        : trip.getCompletedAt(),

                days
        );
    }

    private static String displayStatus(
            ItineraryItem item,
            ActivityProgress a,
            String dayStatus) {

        if (a != null
                && (COMPLETED.equals(a.getStatus())
                || SKIPPED.equals(a.getStatus()))) {
            return a.getStatus();
        }

        // Web hiện coi mọi điểm thiếu tiến độ là PENDING.
        // Chỉ chuyển trạng thái hiển thị khi ngày đã bắt đầu,
        // không tạo bản ghi SKIPPED trong DB.
        if (!NOT_STARTED.equals(dayStatus)
                && !TripNavigationService.isScheduledStop(item)) {
            return SKIPPED;
        }

        return PENDING;
    }

    private static ApiException notFound(String message) {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                message
        );
    }

    private static ApiException conflict(String message) {
        return new ApiException(
                HttpStatus.CONFLICT,
                message
        );
    }
}