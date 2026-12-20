package com.dtrps.modules.user.service;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.itinerary.service.PreferenceQuestionService;
import com.dtrps.modules.itinerary.service.FormOptionService;
import com.dtrps.modules.poi.entity.SpecialNeed;
import com.dtrps.modules.poi.repository.PlaceCategoryRepository;
import com.dtrps.modules.poi.repository.SpecialNeedRepository;
import com.dtrps.modules.user.dto.PreferenceResponse;
import com.dtrps.modules.user.dto.UpdatePreferencesRequest;
import com.dtrps.modules.user.entity.Preference;
import com.dtrps.modules.user.repository.PreferenceRepository;
import com.dtrps.modules.user.repository.UserRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PreferenceService {
  private static final String UNKNOWN_OPTION = "Lựa chọn không hợp lệ";

  private final PreferenceRepository preferenceRepository;
  private final UserRepository userRepository;
  private final PlaceCategoryRepository categoryRepository;
  private final SpecialNeedRepository specialNeedRepository;
  private final PreferenceQuestionService preferenceQuestionService;
  private final FormOptionService formOptionService;

  public PreferenceService(
      PreferenceRepository preferenceRepository,
      UserRepository userRepository,
      PlaceCategoryRepository categoryRepository,
      SpecialNeedRepository specialNeedRepository,
      PreferenceQuestionService preferenceQuestionService, FormOptionService formOptionService) {
    this.preferenceRepository = preferenceRepository;
    this.userRepository = userRepository;
    this.categoryRepository = categoryRepository;
    this.specialNeedRepository = specialNeedRepository;
    this.preferenceQuestionService = preferenceQuestionService;
    this.formOptionService = formOptionService;
  }

  @Transactional(readOnly = true)
  public PreferenceResponse get(Long userId) {
    return preferenceRepository
        .findByUserUserId(userId)
        .map(PreferenceResponse::from)
        .orElseGet(PreferenceResponse::empty);
  }

  @Transactional
  public PreferenceResponse update(Long userId, UpdatePreferencesRequest request) {
    Preference preference =
        preferenceRepository.findByUserUserId(userId).orElseGet(() -> newPreference(userId));
    preference.setNotes(request.notes());
    preference.setInterests(resolve(request.interests(), categoryRepository::findByCodeIn));
    if (!request.specialNeeds().isEmpty()) {
      var allowedNeeds = new HashSet<>(formOptionService.validCodes("SPECIAL_NEED"));
      preference.getSpecialNeeds().stream().map(SpecialNeed::getCode).forEach(allowedNeeds::add);
      if (!allowedNeeds.containsAll(request.specialNeeds())) {
        throw new ApiException(HttpStatus.BAD_REQUEST, UNKNOWN_OPTION);
      }
    }
    preference.setSpecialNeeds(
        resolve(request.specialNeeds(), specialNeedRepository::findByCodeIn));
    preference.setExperiencePreferences(
        validateExperiencePreferences(request.experiencePreferences(), preference.getExperiencePreferences()));
    return PreferenceResponse.from(preferenceRepository.save(preference));
  }

  private List<String> validateExperiencePreferences(List<String> codes, List<String> existing) {
    Set<String> validCodes = new HashSet<>(preferenceQuestionService.validCodes());
    if (existing != null) validCodes.addAll(existing);
    for (String code : codes) {
      if (!validCodes.contains(code)) {
        throw new ApiException(HttpStatus.BAD_REQUEST, UNKNOWN_OPTION);
      }
    }
    return List.copyOf(codes);
  }

  private Preference newPreference(Long userId) {
    Preference preference = new Preference();
    preference.setUser(userRepository.getReferenceById(userId));
    return preference;
  }

  private static <T> Set<T> resolve(Set<String> codes, Function<Set<String>, List<T>> finder) {
    Set<T> found = new HashSet<>(finder.apply(codes));
    if (found.size() != codes.size()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, UNKNOWN_OPTION);
    }
    return found;
  }
}
