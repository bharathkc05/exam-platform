package com.examplatform.delivery.web;

import com.examplatform.delivery.application.CandidateResultService;
import com.examplatform.delivery.application.ExamViews;
import com.examplatform.delivery.application.ResultService;
import com.examplatform.delivery.application.ResultViews;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Grading and results (PRD GRD-6, RES-1..4, SAV-5; ARCHITECTURE §6.2 delivery). */
@RestController
class ResultController {

    record DecisionRequest(@NotNull @Pattern(regexp = "ACCEPTED|IGNORED") String decision) {
    }

    private final ResultService results;
    private final CandidateResultService candidateResults;

    ResultController(ResultService results, CandidateResultService candidateResults) {
        this.results = results;
        this.candidateResults = candidateResults;
    }

    /** GRD-6: 202 with the override and how many graded attempts were re-scored. */
    @PostMapping("/api/exams/{examId}/regrades")
    @PreAuthorize("hasRole('EXAMINER')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResultViews.RegradeResult regrade(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId,
                                      @RequestBody @NotNull ResultService.RegradeInput input, HttpServletRequest http) {
        return results.regrade(actor, examId, input, RequestOrigin.of(http));
    }

    @GetMapping("/api/exams/{examId}/attempts/{attemptId}/score-history")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    List<ResultViews.HistoryEntry> history(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId,
                                           @PathVariable UUID attemptId) {
        return results.history(actor, examId, attemptId);
    }

    /** RES-1 MANUAL mode. */
    @PostMapping("/api/exams/{examId}/release")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView release(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId,
                               HttpServletRequest http) {
        return results.release(actor, examId, RequestOrigin.of(http));
    }

    @PostMapping("/api/exams/{examId}/archive")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView archive(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId,
                               HttpServletRequest http) {
        return results.archive(actor, examId, RequestOrigin.of(http));
    }

    @GetMapping("/api/exams/{examId}/late-answers")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    List<ResultViews.LateAnswerView> lateAnswers(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId) {
        return results.lateAnswers(actor, examId);
    }

    /** SAV-5: the examiner accepts or ignores a late answer (audited). */
    @PostMapping("/api/attempts/{attemptId}/late-answers/{lateId}/decision")
    @PreAuthorize("hasRole('EXAMINER')")
    ResultViews.LateAnswerView decide(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID attemptId,
                                      @PathVariable UUID lateId, @RequestBody @Valid DecisionRequest request,
                                      HttpServletRequest http) {
        return results.decideLate(actor, attemptId, lateId, "ACCEPTED".equals(request.decision()), RequestOrigin.of(http));
    }

    @GetMapping("/api/exams/{examId}/dashboard")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    ResultViews.Dashboard dashboard(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId) {
        return results.dashboard(actor, examId);
    }

    /** RES-4. */
    @GetMapping("/api/exams/{examId}/results.csv")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    ResponseEntity<byte[]> csv(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID examId,
                               @RequestParam(defaultValue = "false") boolean includeInvalidated, HttpServletRequest http) {
        String csv = results.exportCsv(actor, examId, includeInvalidated, RequestOrigin.of(http));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("results-" + examId + ".csv").build().toString())
                .body(csv.getBytes(StandardCharsets.UTF_8));
    }

    /** RES-2: the candidate's own released result. */
    @GetMapping("/api/me/results/{attemptId}")
    @PreAuthorize("hasRole('STUDENT')")
    ResultViews.MyResult myResult(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId) {
        return candidateResults.myResult(user, attemptId);
    }
}
