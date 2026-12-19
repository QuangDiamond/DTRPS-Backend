package com.dtrps.modules.itinerary.repository;

import com.dtrps.modules.itinerary.entity.PreferenceQuestion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PreferenceQuestionRepository extends JpaRepository<PreferenceQuestion, Long> {

  List<PreferenceQuestion> findAllByOrderBySortOrderAsc();

  List<PreferenceQuestion> findByActiveTrueOrderBySortOrderAsc();

  Optional<PreferenceQuestion> findByCodeIgnoreCase(String code);

  boolean existsByCodeIgnoreCase(String code);

  boolean existsByCodeIgnoreCaseAndQuestionIdNot(String code, Long questionId);
}
