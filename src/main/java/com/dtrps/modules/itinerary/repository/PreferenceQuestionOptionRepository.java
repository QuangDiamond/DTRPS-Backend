package com.dtrps.modules.itinerary.repository;

import com.dtrps.modules.itinerary.entity.PreferenceQuestionOption;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PreferenceQuestionOptionRepository
    extends JpaRepository<PreferenceQuestionOption, Long> {
  List<PreferenceQuestionOption> findAllByOrderByOptionIdAsc();

  boolean existsByCodeIgnoreCase(String code);

  List<PreferenceQuestionOption> findByQuestion_QuestionIdOrderBySortOrderAsc(Long questionId);

  List<PreferenceQuestionOption> findByActiveTrueAndQuestion_ActiveTrueOrderBySortOrderAsc();

  boolean existsByQuestion_QuestionIdAndCodeIgnoreCase(Long questionId, String code);

  boolean existsByQuestion_QuestionIdAndCodeIgnoreCaseAndOptionIdNot(
      Long questionId, String code, Long optionId);
}
