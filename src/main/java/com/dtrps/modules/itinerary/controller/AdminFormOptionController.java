package com.dtrps.modules.itinerary.controller;

import com.dtrps.modules.itinerary.dto.FormOptionDtos.AdminFormOption;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.AdminFormOptionRequest;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.FormOptionStatusRequest;
import com.dtrps.modules.itinerary.dto.FormOptionDtos.GroupResponse;
import com.dtrps.modules.itinerary.service.FormOptionService;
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

/** Admin CRUD for the generic option groups (companion, budget, pace, dining style...). */
@RestController
@RequestMapping("/api/admin/form-options")
@PreAuthorize("hasRole('ADMIN')")
public class AdminFormOptionController {
  private final FormOptionService formOptionService;

  public AdminFormOptionController(FormOptionService formOptionService) {
    this.formOptionService = formOptionService;
  }

  @GetMapping
  public List<GroupResponse> groups() {
    return formOptionService.groups();
  }

  @GetMapping("/{groupCode}")
  public List<AdminFormOption> list(@PathVariable String groupCode) {
    return formOptionService.adminList(groupCode);
  }

  @PostMapping("/{groupCode}")
  @ResponseStatus(HttpStatus.CREATED)
  public AdminFormOption create(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String groupCode,
      @Valid @RequestBody AdminFormOptionRequest request) {
    return formOptionService.create(CurrentUser.id(jwt), groupCode, request);
  }

  @PutMapping("/options/{optionId}")
  public AdminFormOption update(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long optionId,
      @Valid @RequestBody AdminFormOptionRequest request) {
    return formOptionService.update(CurrentUser.id(jwt), optionId, request);
  }

  @PutMapping("/options/{optionId}/status")
  public AdminFormOption changeStatus(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable Long optionId,
      @Valid @RequestBody FormOptionStatusRequest request) {
    return formOptionService.changeStatus(CurrentUser.id(jwt), optionId, request.active());
  }
}
