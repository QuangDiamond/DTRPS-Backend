package com.dtrps.modules.itinerary.repository;

import com.dtrps.modules.itinerary.entity.FormOption;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;

public interface FormOptionRepository extends JpaRepository<FormOption, Long> {
  @EntityGraph(attributePaths = "group")
  List<FormOption> findAllByOrderBySortOrderAscOptionIdAsc();

  List<FormOption> findByGroup_GroupCodeOrderBySortOrderAsc(String groupCode);

  List<FormOption> findByGroup_GroupCodeAndActiveTrueOrderBySortOrderAsc(String groupCode);

  List<FormOption> findByActiveTrueOrderBySortOrderAsc();

  boolean existsByGroup_GroupCodeAndOptionCodeIgnoreCase(String groupCode, String optionCode);

  boolean existsByGroup_GroupCodeAndOptionCodeIgnoreCaseAndOptionIdNot(
      String groupCode, String optionCode, Long optionId);
}
