package com.examplatform.delivery.web;

import com.examplatform.delivery.application.AttemptService;
import com.examplatform.delivery.application.AttemptViews;
import com.examplatform.delivery.application.AutosaveService;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Candidate attempt runtime (PRD ATT-1..9, SAV-1, SAV-6; ARCHITECTURE §6.2 delivery). */
@RestController
@RequestMapping("/api/attempts/{attemptId}")
@PreAuthorize("hasRole('STUDENT')")
class AttemptController {

    record StartRequest(@Size(max = 64) String accessCode) {
    }

    record SaveRequest(@NotNull @Positive Long clientSeq, @NotNull AnswerPayload payload) {
    }

    private final AttemptService attempts;
    private final AutosaveService autosave;

    AttemptController(AttemptService attempts, AutosaveService autosave) {
        this.attempts = attempts;
        this.autosave = autosave;
    }

    /** Start (READY) or resume (running) behind the single-session lock. */
    @PostMapping("/start")
    AttemptViews.Started start(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                               @RequestBody(required = false) @Valid StartRequest request, HttpServletRequest http) {
        return attempts.start(user, attemptId, request == null ? null : request.accessCode(), RequestOrigin.of(http));
    }

    @GetMapping("/state")
    AttemptViews.StateView state(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                 HttpServletRequest http) {
        return attempts.state(user, attemptId, RequestOrigin.of(http));
    }

    @GetMapping("/sections/{ordinal}")
    AttemptViews.Section section(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                 @PathVariable int ordinal) {
        return attempts.section(user, attemptId, ordinal);
    }

    @PostMapping("/sections/{ordinal}/leave")
    AttemptViews.Started leaveSection(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                      @PathVariable int ordinal, HttpServletRequest http) {
        return attempts.leaveSection(user, attemptId, ordinal, RequestOrigin.of(http));
    }

    /** PRD SAV-1: acknowledged only after the commit; idempotent by clientSeq. */
    @PutMapping("/answers/{itemKey}")
    AttemptViews.SaveAck save(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                              @PathVariable @Size(max = 128) String itemKey, @RequestBody @Valid SaveRequest request,
                              HttpServletRequest http) {
        return autosave.save(user, attemptId, itemKey, request.clientSeq(), request.payload(), RequestOrigin.of(http));
    }

    /** PRD ATT-8/9; honors {@code Idempotency-Key}. */
    @PostMapping("/submit")
    AttemptViews.Receipt submit(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                HttpServletRequest http) {
        return attempts.submit(user, attemptId, RequestOrigin.of(http));
    }
}
