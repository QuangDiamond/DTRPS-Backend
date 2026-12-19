package com.dtrps.modules.itinerary.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.AdminFormOption;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.AdminFormOptionRequest;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.FormOptionResponse;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.GroupResponse;
import com.dtrps.modules.itinerary.entity.FormOption;
import com.dtrps.modules.itinerary.entity.FormOptionGroup;
import com.dtrps.modules.itinerary.repository.FormOptionGroupRepository;
import com.dtrps.modules.itinerary.repository.FormOptionRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Companion type, budget tier, travel pace, dining style... one generic table pair backs every
 * flat group of selectable options so an admin can add/relabel/reorder/disable options without a
 * backend redeploy. Codes are fixed once created because the mobile/web clients and saved plans
 * refer to them by code.
 */
@Service
public class FormOptionService {
  static final String AUDIT_ENTITY = "form_options";
  static final String ACTION_CREATED = "FORM_OPTION_CREATED";
  static final String ACTION_UPDATED = "FORM_OPTION_UPDATED";
  static final String ACTION_STATUS = "FORM_OPTION_STATUS_CHANGED";

  private static final String UNKNOWN_GROUP = "Nhóm tuỳ chọn không hợp lệ";
  private static final String NOT_FOUND = "Không tìm thấy tuỳ chọn";
  private static final String MISSING_CODE = "Vui lòng nhập mã tuỳ chọn";
  private static final String DUPLICATE_CODE = "Mã tuỳ chọn đã tồn tại trong nhóm này";

  private final FormOptionGroupRepository groupRepository;
  private final FormOptionRepository optionRepository;
  private final AuditService auditService;

  /** Active codes per group, invalidated whole on any write — reads happen far more than writes. */
  private final ConcurrentHashMap<String, Set<String>> validCodesCache = new ConcurrentHashMap<>();

  public FormOptionService(
      FormOptionGroupRepository groupRepository,
      FormOptionRepository optionRepository,
      AuditService auditService) {
    this.groupRepository = groupRepository;
    this.optionRepository = optionRepository;
    this.auditService = auditService;
  }

  @Transactional(readOnly = true)
  public List<GroupResponse> groups() {
    return groupRepository.findAll().stream()
        .map(group -> new GroupResponse(group.getGroupCode(), group.getLabel()))
        .sorted(Comparator.comparing(GroupResponse::code))
        .toList();
  }

  /** Active options of a group, in display order — what travelers see. */
  @Transactional(readOnly = true)
  public List<FormOptionResponse> list(String groupCode) {
    return optionRepository.findByGroup_GroupCodeAndActiveTrueOrderBySortOrderAsc(groupCode).stream()
        .map(FormOptionService::toResponse)
        .toList();
  }

  /** Every option of a group, inactive included — what the admin screen shows. */
  @Transactional(readOnly = true)
  public List<AdminFormOption> adminList(String groupCode) {
    group(groupCode);
    return optionRepository.findByGroup_GroupCodeOrderBySortOrderAsc(groupCode).stream()
        .map(FormOptionService::toAdminItem)
        .toList();
  }

  @Transactional
  public AdminFormOption create(Long adminId, String groupCode, AdminFormOptionRequest request) {
    FormOptionGroup group = group(groupCode);
    if (request.code() == null || request.code().isBlank()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, MISSING_CODE);
    }
    String code = request.code().trim();
    if (optionRepository.existsByGroup_GroupCodeAndOptionCodeIgnoreCase(groupCode, code)) {
      throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_CODE);
    }
    FormOption option = new FormOption();
    option.setGroup(group);
    option.setOptionCode(code);
    applyFields(option, request);
    optionRepository.saveAndFlush(option);
    invalidateCache(groupCode);
    auditService.record(adminId, ACTION_CREATED, AUDIT_ENTITY, option.getOptionId(), code);
    return toAdminItem(option);
  }

  /** Label, icon, extra and order can change; the code and group stay. */
  @Transactional
  public AdminFormOption update(Long adminId, Long optionId, AdminFormOptionRequest request) {
    FormOption option = option(optionId);
    applyFields(option, request);
    optionRepository.flush();
    invalidateCache(option.getGroup().getGroupCode());
    auditService.record(adminId, ACTION_UPDATED, AUDIT_ENTITY, optionId);
    return toAdminItem(option);
  }

  /** Disabling hides the option from travelers; plans/profiles already using it keep the code. */
  @Transactional
  public AdminFormOption changeStatus(Long adminId, Long optionId, boolean active) {
    FormOption option = option(optionId);
    option.setActive(active);
    optionRepository.flush();
    invalidateCache(option.getGroup().getGroupCode());
    auditService.record(
        adminId, ACTION_STATUS, AUDIT_ENTITY, optionId, active ? "ACTIVE" : "INACTIVE");
    return toAdminItem(option);
  }

  /** Active codes of a group — for backend validation, so an admin's change takes effect live. */
  public Set<String> validCodes(String groupCode) {
    return validCodesCache.computeIfAbsent(
        groupCode,
        code ->
            optionRepository.findByGroup_GroupCodeAndActiveTrueOrderBySortOrderAsc(code).stream()
                .map(FormOption::getOptionCode)
                .collect(Collectors.toUnmodifiableSet()));
  }

  private void invalidateCache(String groupCode) {
    validCodesCache.remove(groupCode);
  }

  private void applyFields(FormOption option, AdminFormOptionRequest request) {
    option.setLabel(request.label().trim());
    option.setIcon(blankToNull(request.icon()));
    option.setExtra(request.extra());
    option.setSortOrder(request.sortOrder());
  }

  private FormOptionGroup group(String code) {
    return groupRepository
        .findById(code)
        .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, UNKNOWN_GROUP));
  }

  private FormOption option(Long optionId) {
    return optionRepository
        .findById(optionId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND));
  }

  private static FormOptionResponse toResponse(FormOption option) {
    return new FormOptionResponse(
        option.getOptionCode(), option.getLabel(), option.getIcon(), option.getExtra());
  }

  private static AdminFormOption toAdminItem(FormOption option) {
    return new AdminFormOption(
        option.getOptionId(),
        option.getOptionCode(),
        option.getLabel(),
        option.getIcon(),
        option.getExtra(),
        option.getSortOrder(),
        option.isActive());
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
