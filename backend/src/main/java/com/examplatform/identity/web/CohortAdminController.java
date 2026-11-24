package com.examplatform.identity.web;

import com.examplatform.identity.application.CohortService;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN cohort management (PRD USR-3; ARCHITECTURE §6.2). */
@RestController
@RequestMapping("/api/admin/cohorts")
@PreAuthorize("hasRole('ADMIN')")
class CohortAdminController {

    record CreateCohortRequest(@NotBlank @Size(max = 32) String code, @NotBlank @Size(max = 200) String name) {
    }

    record MembersRequest(@NotNull Set<@NotNull UUID> userIds) {
    }

    private final CohortService cohorts;

    CohortAdminController(CohortService cohorts) {
        this.cohorts = cohorts;
    }

    @GetMapping
    List<CohortService.CohortSummary> list() {
        return cohorts.list();
    }

    @GetMapping("/{id}")
    CohortService.CohortDetail get(@PathVariable UUID id) {
        return cohorts.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CohortService.CohortSummary create(@AuthenticationPrincipal CurrentUser actor,
                                       @Valid @RequestBody CreateCohortRequest request, HttpServletRequest http) {
        return cohorts.create(actor, request.code(), request.name(), RequestOrigin.of(http));
    }

    @PutMapping("/{id}/members")
    CohortService.CohortDetail replaceMembers(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                                              @Valid @RequestBody MembersRequest request, HttpServletRequest http) {
        return cohorts.replaceMembers(actor, id, request.userIds(), RequestOrigin.of(http));
    }
}
