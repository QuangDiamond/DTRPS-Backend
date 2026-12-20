
package com.dtrps.modules.poi.controller;

import com.dtrps.modules.itinerary.dto.FormOptionDtos.FormOptionResponse;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.QuestionResponse;
import com.dtrps.modules.itinerary.service.FormOptionService;
import com.dtrps.modules.itinerary.service.PreferenceQuestionService;
import com.dtrps.modules.poi.dto.CategoryGroupResponse;
import com.dtrps.modules.poi.dto.ProvinceResponse;
import com.dtrps.modules.poi.dto.ReferenceItem;
import com.dtrps.modules.poi.service.ReferenceDataService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public read-only reference lists for forms and filters. */
@RestController
@RequestMapping("/api/reference")
public class ReferenceController {

    private final ReferenceDataService referenceDataService;
    private final FormOptionService formOptionService;
    private final PreferenceQuestionService preferenceQuestionService;

    public ReferenceController(
            ReferenceDataService referenceDataService,
            FormOptionService formOptionService,
            PreferenceQuestionService preferenceQuestionService) {
        this.referenceDataService = referenceDataService;
        this.formOptionService = formOptionService;
        this.preferenceQuestionService = preferenceQuestionService;
    }

    /** Companion type, budget tier, travel pace, dining style... admin-managed, one group at a time. */
    @GetMapping("/form-options/{groupCode}")
    public List<FormOptionResponse> formOptions(@PathVariable String groupCode) {
        return formOptionService.list(groupCode);
    }

    /** The "personalization" preference questions and their answer options, admin-managed. */
    @GetMapping("/preference-questions")
    public List<QuestionResponse> preferenceQuestions() {
        return preferenceQuestionService.list();
    }

    @GetMapping("/provinces")
    public List<ProvinceResponse> provinces() {
        return referenceDataService.provinces();
    }

    @GetMapping("/categories")
    public List<CategoryGroupResponse> categories() {
        return referenceDataService.categories();
    }

    @GetMapping("/interests")
    public List<ReferenceItem> interests() {
        return referenceDataService.interests();
    }

    @GetMapping("/special-needs")
    public List<ReferenceItem> specialNeeds() {
        return formOptionService.list("SPECIAL_NEED").stream()
            .map(option -> new ReferenceItem(option.code(), option.label())).toList();
    }
}
