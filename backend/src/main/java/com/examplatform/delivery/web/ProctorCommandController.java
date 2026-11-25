package com.examplatform.delivery.web;

import com.examplatform.delivery.application.ProctorCommandService;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Proctor/admin attempt commands (PRD §7.1, ATT-2, AUTH-6, F23; AD-8). REST with {@code Idempotency-Key}; a lost race
 * returns 409 with the current state. Assignment is checked in the service.
 */
@RestController
@PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
class ProctorCommandController {

    record ReasonRequest(@NotBlank @Size(max = 1_000) String reason) {
    }

    record ExtendRequest(@NotBlank @Size(max = 1_000) String reason, @NotNull @Min(1) @Max(240) Integer minutes) {
    }

    private final ProctorCommandService commands;

    ProctorCommandController(ProctorCommandService commands) {
        this.commands = commands;
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/pause")
    ProctorCommandService.ControlView pause(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                            @RequestBody @Valid ReasonRequest request, HttpServletRequest http) {
        return commands.pause(actor, attemptId, request.reason(), RequestOrigin.of(http));
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/resume")
    ProctorCommandService.ControlView resume(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                             @RequestBody @Valid ReasonRequest request, HttpServletRequest http) {
        return commands.resume(actor, attemptId, request.reason(), RequestOrigin.of(http));
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/extend")
    ProctorCommandService.ControlView extend(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                             @RequestBody @Valid ExtendRequest request, HttpServletRequest http) {
        return commands.extend(actor, attemptId, request.minutes(), request.reason(), RequestOrigin.of(http));
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/terminate")
    ProctorCommandService.ControlView terminate(@AuthenticationPrincipal CurrentUser actor,
                                                @PathVariable UUID attemptId,
                                                @RequestBody @Valid ReasonRequest request, HttpServletRequest http) {
        return commands.terminate(actor, attemptId, request.reason(), RequestOrigin.of(http));
    }

    @PostMapping("/api/admin/attempts/{attemptId}/lock/release")
    ProctorCommandService.ControlView releaseLock(@AuthenticationPrincipal CurrentUser actor,
                                                  @PathVariable UUID attemptId, HttpServletRequest http) {
        return commands.releaseLock(actor, attemptId, RequestOrigin.of(http));
    }
}
