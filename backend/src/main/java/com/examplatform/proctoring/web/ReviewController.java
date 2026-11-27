package com.examplatform.proctoring.web;

import com.examplatform.proctoring.application.ReviewService;
import com.examplatform.proctoring.application.ReviewViews;
import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Human review queue (PRD REV-1..6, RES-3; ARCHITECTURE §6.2 proctoring). Access is checked per exam in the service. */
@RestController
@PreAuthorize("hasAnyRole('PROCTOR', 'EXAMINER', 'ADMIN')")
class ReviewController {

    record ResolveRequest(@NotNull ReviewCase.Outcome outcome, @NotBlank @Size(max = 4_000) String note) {
    }

    record TextRequest(@NotBlank @Size(max = 4_000) String text) {
    }

    private final ReviewService reviews;

    ReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    @GetMapping("/api/review/cases")
    List<ReviewViews.CaseSummary> queue(@AuthenticationPrincipal CurrentUser actor,
                                        @RequestParam(required = false) UUID examId,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(required = false) String band,
                                        @RequestParam(required = false) String code,
                                        @RequestParam(required = false) UUID assignee,
                                        @RequestParam(required = false) Integer limit) {
        return reviews.queue(actor, examId, status, band, code, assignee, limit);
    }

    @GetMapping("/api/review/cases/{caseId}")
    ReviewViews.CaseDetail detail(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId) {
        return reviews.detail(actor, caseId);
    }

    @PostMapping("/api/review/cases/{caseId}/claim")
    ReviewViews.CaseDetail claim(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId,
                                 HttpServletRequest http) {
        return reviews.claim(actor, caseId, RequestOrigin.of(http));
    }

    @PostMapping("/api/review/cases/{caseId}/release")
    ReviewViews.CaseDetail release(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId,
                                   HttpServletRequest http) {
        return reviews.release(actor, caseId, RequestOrigin.of(http));
    }

    @PostMapping("/api/review/cases/{caseId}/resolve")
    ReviewViews.CaseDetail resolve(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId,
                                   @RequestBody @Valid ResolveRequest request, HttpServletRequest http) {
        return reviews.resolve(actor, caseId, request.outcome(), request.note(), RequestOrigin.of(http));
    }

    @PostMapping("/api/review/cases/{caseId}/reopen")
    @PreAuthorize("hasRole('ADMIN')")
    ReviewViews.CaseDetail reopen(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId,
                                  @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return reviews.reopen(actor, caseId, request.text(), RequestOrigin.of(http));
    }

    @PostMapping("/api/review/cases/{caseId}/notes")
    ReviewViews.CaseDetail note(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID caseId,
                                @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return reviews.addNote(actor, caseId, request.text(), RequestOrigin.of(http));
    }

    /** REV-1: an examiner opens a case manually. */
    @PostMapping("/api/review/attempts/{attemptId}/case")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    ReviewViews.CaseDetail open(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                HttpServletRequest http) {
        return reviews.openManually(actor, attemptId, RequestOrigin.of(http));
    }

    /** REV-6. */
    @PostMapping("/api/review/flags/{flagId}/dismiss")
    ReviewViews.FlagView dismiss(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID flagId,
                                 @RequestBody @Valid TextRequest request, HttpServletRequest http) {
        return reviews.dismissFlag(actor, flagId, request.text(), RequestOrigin.of(http));
    }

    /** RES-3: flag summary and review progress for the exam dashboard. */
    @GetMapping("/api/exams/{examId}/flag-summary")
    @PreAuthorize("hasAnyRole('PROCTOR', 'EXAMINER', 'ADMIN')")
    ReviewViews.FlagSummary flagSummary(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId) {
        return reviews.flagSummary(actor, examId);
    }
}
