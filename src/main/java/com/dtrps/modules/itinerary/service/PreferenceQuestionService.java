package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestion;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionOption;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionOptionRequest;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionRequest;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.QuestionOptionResponse;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.QuestionResponse;
import com.dtrps.modules.itinerary.entity.PreferenceQuestion;
import com.dtrps.modules.itinerary.entity.PreferenceQuestionOption;
import com.dtrps.modules.itinerary.repository.PreferenceQuestionOptionRepository;
import com.dtrps.modules.itinerary.repository.PreferenceQuestionRepository;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The traveler "personalization" questions (purpose/style/experience/memory...) and their answer
 * options. Set once per user on the preferences screen, reused for every new trip plan. Admin can
 * add/relabel/reorder/disable questions and options without a backend redeploy.
 */
@Service
public class PreferenceQuestionService {
  static final String AUDIT_ENTITY = "preference_questions";
  static final String ACTION_QUESTION_CREATED = "PREFERENCE_QUESTION_CREATED";
  static final String ACTION_QUESTION_UPDATED = "PREFERENCE_QUESTION_UPDATED";
  static final String ACTION_QUESTION_STATUS = "PREFERENCE_QUESTION_STATUS_CHANGED";
  static final String ACTION_OPTION_CREATED = "PREFERENCE_QUESTION_OPTION_CREATED";
  static final String ACTION_OPTION_UPDATED = "PREFERENCE_QUESTION_OPTION_UPDATED";
  static final String ACTION_OPTION_STATUS = "PREFERENCE_QUESTION_OPTION_STATUS_CHANGED";

  private static final String NOT_FOUND = "Không tìm thấy câu hỏi";
  private static final String OPTION_NOT_FOUND = "Không tìm thấy lựa chọn";
  private static final String MISSING_CODE = "Vui lòng nhập mã";
  private static final String DUPLICATE_QUESTION_CODE = "Mã câu hỏi đã tồn tại";
  private static final String DUPLICATE_OPTION_CODE = "Mã lựa chọn đã tồn tại trong câu hỏi này";

  private final PreferenceQuestionRepository questionRepository;
  private final PreferenceQuestionOptionRepository optionRepository;
  private final AuditService auditService;

  /** Union of every active option code across active questions — invalidated whole on any write. */
  private final RecommendationOptionValidator validator;

  public PreferenceQuestionService(
      PreferenceQuestionRepository questionRepository,
      PreferenceQuestionOptionRepository optionRepository,
      AuditService auditService, RecommendationOptionValidator validator) {
    this.questionRepository = questionRepository;
    this.optionRepository = optionRepository;
    this.auditService = auditService;
    this.validator = validator;
  }

  @Transactional(readOnly = true)
  public List<QuestionResponse> list() {
    return questionRepository.findByActiveTrueOrderBySortOrderAsc().stream()
        .map(
            question ->
                new QuestionResponse(
                    question.getCode(),
                    question.getIcon(),
                    question.getTitle(),
                    question.getSubtitle(),
                    optionRepository
                        .findByQuestion_QuestionIdOrderBySortOrderAsc(question.getQuestionId())
                        .stream()
                        .filter(PreferenceQuestionOption::isActive)
                        .map(
                            option ->
                                new QuestionOptionResponse(
                                    option.getCode(), option.getEmoji(), option.getLabel(), option.getRecommendationConfig()))
                        .toList()))
        .toList();
  }

  @Transactional(readOnly = true)
  public List<AdminQuestion> adminList() {
    return questionRepository.findAllByOrderBySortOrderAsc().stream()
        .map(this::toAdminQuestion)
        .toList();
  }

  @Transactional
  public AdminQuestion createQuestion(Long adminId, AdminQuestionRequest request) {
    requireCode(request.code());
    String code = request.code().trim();
    if (questionRepository.existsByCodeIgnoreCase(code)) {
      throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_QUESTION_CODE);
    }
    PreferenceQuestion question = new PreferenceQuestion();
    question.setCode(code);
    applyQuestionFields(question, request);
    questionRepository.saveAndFlush(question);
    auditService.record(adminId, ACTION_QUESTION_CREATED, AUDIT_ENTITY, question.getQuestionId(), code);
    return toAdminQuestion(question);
  }

  @Transactional
  public AdminQuestion updateQuestion(Long adminId, Long questionId, AdminQuestionRequest request) {
    PreferenceQuestion question = question(questionId);
    applyQuestionFields(question, request);
    questionRepository.flush();
    auditService.record(adminId, ACTION_QUESTION_UPDATED, AUDIT_ENTITY, questionId);
    return toAdminQuestion(question);
  }

  @Transactional
  public AdminQuestion changeQuestionStatus(Long adminId, Long questionId, boolean active) {
    PreferenceQuestion question = question(questionId);
    question.setActive(active);
    questionRepository.flush();
    auditService.record(
        adminId, ACTION_QUESTION_STATUS, AUDIT_ENTITY, questionId, active ? "ACTIVE" : "INACTIVE");
    return toAdminQuestion(question);
  }

  @Transactional
  public AdminQuestionOption createOption(
      Long adminId, Long questionId, AdminQuestionOptionRequest request) {
    PreferenceQuestion question = question(questionId);
    requireCode(request.code());
    String code = request.code().trim();
    if (optionRepository.existsByCodeIgnoreCase(code)) {
      throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_OPTION_CODE);
    }
    PreferenceQuestionOption option = new PreferenceQuestionOption();
    option.setQuestion(question);
    option.setCode(code);
    applyOptionFields(option, request);
    try {
      optionRepository.saveAndFlush(option);
    } catch (DataIntegrityViolationException conflict) {
      throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_OPTION_CODE);
    }
    auditService.record(adminId, ACTION_OPTION_CREATED, AUDIT_ENTITY, option.getOptionId(), code);
    return toAdminOption(option);
  }

  @Transactional
  public AdminQuestionOption updateOption(
      Long adminId, Long optionId, AdminQuestionOptionRequest request) {
    PreferenceQuestionOption option = option(optionId);
    applyOptionFields(option, request);
    optionRepository.flush();
    auditService.record(adminId, ACTION_OPTION_UPDATED, AUDIT_ENTITY, optionId);
    return toAdminOption(option);
  }

  @Transactional
  public AdminQuestionOption changeOptionStatus(Long adminId, Long optionId, boolean active) {
    PreferenceQuestionOption option = option(optionId);
    if (active) validator.validate("EXPERIENCE", option.getRecommendationConfig());
    option.setActive(active);
    optionRepository.flush();
    auditService.record(
        adminId, ACTION_OPTION_STATUS, AUDIT_ENTITY, optionId, active ? "ACTIVE" : "INACTIVE");
    return toAdminOption(option);
  }

  /** Every active option code across active questions — for backend validation. */
  public Set<String> validCodes() {
    return optionRepository.findByActiveTrueAndQuestion_ActiveTrueOrderBySortOrderAsc().stream()
        .map(PreferenceQuestionOption::getCode).collect(Collectors.toUnmodifiableSet());
  }

  private void applyQuestionFields(PreferenceQuestion question, AdminQuestionRequest request) {
    question.setIcon(blankToNull(request.icon()));
    question.setTitle(request.title().trim());
    question.setSubtitle(blankToNull(request.subtitle()));
    question.setSortOrder(request.sortOrder());
  }

  private void applyOptionFields(PreferenceQuestionOption option, AdminQuestionOptionRequest request) {
    var config = request.recommendationConfig() == null ? option.getRecommendationConfig() : request.recommendationConfig();
    validator.validate("EXPERIENCE", config);
    option.setRecommendationConfig(config);
    option.setEmoji(blankToNull(request.emoji()));
    option.setLabel(request.label().trim());
    option.setSortOrder(request.sortOrder());
  }

  private static void requireCode(String code) {
    if (code == null || code.isBlank()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, MISSING_CODE);
    }
  }

  private PreferenceQuestion question(Long questionId) {
    return questionRepository
        .findById(questionId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND));
  }

  private PreferenceQuestionOption option(Long optionId) {
    return optionRepository
        .findById(optionId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, OPTION_NOT_FOUND));
  }

  private AdminQuestion toAdminQuestion(PreferenceQuestion question) {
    List<AdminQuestionOption> options =
        optionRepository.findByQuestion_QuestionIdOrderBySortOrderAsc(question.getQuestionId()).stream()
            .map(PreferenceQuestionService::toAdminOption)
            .toList();
    return new AdminQuestion(
        question.getQuestionId(),
        question.getCode(),
        question.getIcon(),
        question.getTitle(),
        question.getSubtitle(),
        question.getSortOrder(),
        question.isActive(),
        options);
  }

  private static AdminQuestionOption toAdminOption(PreferenceQuestionOption option) {
    return new AdminQuestionOption(
        option.getOptionId(),
        option.getCode(),
        option.getEmoji(),
        option.getLabel(),
        option.getSortOrder(),
        option.isActive(), option.getRecommendationConfig());
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
