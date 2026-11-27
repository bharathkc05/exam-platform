package com.examplatform.identity.web;

import com.examplatform.identity.application.PrivacyService;
import com.examplatform.shared.events.privacy.PrivacyRequestEvent;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** DPDP data-principal requests (ARCHITECTURE §6.2; PRD PRV-3). */
@RestController
class PrivacyController {

    record NewRequest(@NotNull PrivacyRequestEvent.Kind kind) {
    }

    private final PrivacyService privacy;

    PrivacyController(PrivacyService privacy) {
        this.privacy = privacy;
    }

    @PostMapping("/api/me/privacy-requests")
    @PreAuthorize("hasRole('STUDENT')")
    @ResponseStatus(HttpStatus.CREATED)
    PrivacyService.RequestView request(@AuthenticationPrincipal CurrentUser user, @RequestBody @Valid NewRequest body,
                                       HttpServletRequest http) {
        return privacy.request(user, body.kind(), RequestOrigin.of(http));
    }

    @GetMapping("/api/me/privacy-requests")
    @PreAuthorize("hasRole('STUDENT')")
    List<PrivacyService.RequestView> mine(@AuthenticationPrincipal CurrentUser user) {
        return privacy.mine(user);
    }

    @GetMapping("/api/me/privacy-requests/{requestId}/download")
    @PreAuthorize("hasRole('STUDENT')")
    PrivacyService.Download download(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID requestId,
                                     HttpServletRequest http) {
        return privacy.download(user, requestId, RequestOrigin.of(http));
    }

    @GetMapping("/api/admin/privacy-requests")
    @PreAuthorize("hasRole('ADMIN')")
    List<PrivacyService.RequestView> all() {
        return privacy.all();
    }
}
