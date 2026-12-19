package com.dtrps.modules.itinerary.controller;

import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestion;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionOption;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionOptionRequest;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.AdminQuestionRequest;
import com.dtrps.modules.itinerary.dto.PreferenceQuestionDtos.StatusRequest;
import com.dtrps.modules.itinerary.service.PreferenceQuestionService;
import com.dtrps.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Admin CRUD for the "personalization" preference questions and their answer options. */
@RestController
@RequestMapping("/api/admin/preference-questions")
@PreAuthorize("hasRole('ADMIN')")
public class AdminPreferenceQuestionController {
  private final PreferenceQuestionService preferenceQuestionService;

  public AdminPreferenceQuestionController(PreferenceQuestionService preferenceQuestionService) {
    this.preferenceQuestionService = preferenceQuestionService;
  }

  @GetMapping
  public List<AdminQuestion> list() {
    return preferenceQuestionService.adminList();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public AdminQuestion createQuestion(
      @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AdminQuestionRequest request) {
    return preferenceQuestionService.createQuestion(CurrentUser.id(jwt), request);
  }

  @PutMapping("/{questionId}")
  public AdminQuestion updateQuestion(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long questionId,
      @Valid @RequestBody AdminQuestionRequest request) {
    return preferenceQuestionService.updateQuestion(CurrentUser.id(jwt), questionId, request);
  }

  @PutMapping("/{questionId}/status")
  public AdminQuestion changeQuestionStatus(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long questionId,
      @Valid @RequestBody StatusRequest request) {
    return preferenceQuestionService.changeQuestionStatus(
        CurrentUser.id(jwt), questionId, request.active());
  }

  @PostMapping("/{questionId}/options")
  @ResponseStatus(HttpStatus.CREATED)
  public AdminQuestionOption createOption(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long questionId,
      @Valid @RequestBody AdminQuestionOptionRequest request) {
    return preferenceQuestionService.createOption(CurrentUser.id(jwt), questionId, request);
  }

  @PutMapping("/options/{optionId}")
  public AdminQuestionOption updateOption(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long optionId,
      @Valid @RequestBody AdminQuestionOptionRequest request) {
    return preferenceQuestionService.updateOption(CurrentUser.id(jwt), optionId, request);
  }

  @PutMapping("/options/{optionId}/status")
  public AdminQuestionOption changeOptionStatus(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long optionId,
      @Valid @RequestBody StatusRequest request) {
    return preferenceQuestionService.changeOptionStatus(
        CurrentUser.id(jwt), optionId, request.active());
  }
}
