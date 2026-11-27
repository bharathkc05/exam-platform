package com.examplatform.proctoring.web;

import com.examplatform.proctoring.application.LiveViews;
import com.examplatform.proctoring.application.ProctorActionService;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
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

/**
 * Live proctor actions, raised hands and evidence (ARCHITECTURE §6.2; PRD LIV-3, LIV-5, LIV-7, EVD-1, EVD-3).
 * Commands honour {@code Idempotency-Key} (AD-8); assignment is checked in the service.
 */
@RestController
class ProctorActionController {

    record TextRequest(@NotBlank @Size(max = 4_000) String text) {
    }

    record FeedsRequest(@NotEmpty @Size(max = 2) List<@NotBlank String> feeds) {
    }

    record KeysRequest(@NotEmpty @Size(max = 2) List<@NotBlank @Size(max = 300) String> keys) {
    }

    private final ProctorActionService actions;

    ProctorActionController(ProctorActionService actions) {
        this.actions = actions;
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/warn")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    LiveViews.Message warn(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                           @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return actions.warn(actor, attemptId, request.text(), RequestOrigin.of(http));
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/message")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    LiveViews.Message message(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                              @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return actions.message(actor, attemptId, request.text(), RequestOrigin.of(http));
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/notes")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void note(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
              @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        actions.note(actor, attemptId, request.text(), RequestOrigin.of(http));
    }

    /** PRD LIV-7 / AD-22: upload policies for frames grabbed from the proctor's live view. */
    @PostMapping("/api/proctor/attempts/{attemptId}/capture")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    List<LiveViews.CaptureUpload> capture(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                          @RequestBody @Valid FeedsRequest request) {
        return actions.presignCapture(actor, attemptId, request.feeds());
    }

    @PostMapping("/api/proctor/attempts/{attemptId}/evidence")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    List<LiveViews.Evidence> registerCapture(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                             @RequestBody @Valid KeysRequest request, HttpServletRequest http) {
        return actions.registerCapture(actor, attemptId, request.keys(), RequestOrigin.of(http));
    }

    @GetMapping("/api/proctor/exams/{examId}/hands")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    List<LiveViews.Message> hands(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId) {
        return actions.hands(actor, examId);
    }

    @PostMapping("/api/proctor/hands/{messageId}/dismiss")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void dismissHand(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID messageId, HttpServletRequest http) {
        actions.dismissHand(actor, messageId, RequestOrigin.of(http));
    }

    // ---- candidate ---------------------------------------------------------------------------------------

    @PostMapping("/api/attempts/{attemptId}/raise-hand")
    @PreAuthorize("hasRole('STUDENT')")
    @ResponseStatus(HttpStatus.CREATED)
    LiveViews.Message raiseHand(@AuthenticationPrincipal CurrentUser student, @PathVariable UUID attemptId,
                                @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return actions.raiseHand(student, attemptId, request.text(), RequestOrigin.of(http));
    }

    @GetMapping("/api/attempts/{attemptId}/messages")
    @PreAuthorize("hasRole('STUDENT')")
    List<LiveViews.Message> pending(@AuthenticationPrincipal CurrentUser student, @PathVariable UUID attemptId) {
        return actions.pending(student, attemptId);
    }

    @PostMapping("/api/attempts/{attemptId}/messages/{messageId}/ack")
    @PreAuthorize("hasRole('STUDENT')")
    LiveViews.Message acknowledge(@AuthenticationPrincipal CurrentUser student, @PathVariable UUID attemptId,
                                  @PathVariable UUID messageId, HttpServletRequest http) {
        return actions.acknowledge(student, attemptId, messageId, RequestOrigin.of(http));
    }

    // ---- reviewers ---------------------------------------------------------------------------------------

    @GetMapping("/api/review/attempts/{attemptId}/evidence")
    @PreAuthorize("hasAnyRole('PROCTOR', 'EXAMINER', 'ADMIN')")
    List<LiveViews.Evidence> evidence(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId) {
        return actions.evidence(actor, attemptId);
    }

    @GetMapping("/api/evidence/{evidenceId}/url")
    @PreAuthorize("hasAnyRole('PROCTOR', 'EXAMINER', 'ADMIN')")
    LiveViews.EvidenceUrl evidenceUrl(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID evidenceId,
                                      HttpServletRequest http) {
        return actions.evidenceUrl(actor, evidenceId, RequestOrigin.of(http));
    }
}
