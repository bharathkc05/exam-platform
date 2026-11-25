package com.examplatform.delivery.web;

import com.examplatform.delivery.application.ExamInput;
import com.examplatform.delivery.application.ExamService;
import com.examplatform.delivery.application.ExamViews;
import com.examplatform.delivery.application.SnapshotService;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

/** Exam configuration and lifecycle (PRD EXM-1..7, ACC-1, SNP-3; ARCHITECTURE §6.2 delivery). */
@RestController
@RequestMapping("/api/exams")
class ExamController {

    record AccommodationRequest(@Min(0) @Max(1440) Integer extraMinutes, @Min(0) @Max(100) Integer extraPercent,
                                boolean accessibilityMode, @Size(max = 2_000) String notes) {
    }

    record ProctorsRequest(@NotNull List<ExamViews.@Valid @NotNull ProctorAssignmentView> assignments) {
    }

    record OwnersRequest(@NotNull Set<@NotNull UUID> coOwnerIds) {
    }

    private final ExamService exams;
    private final SnapshotService snapshots;

    ExamController(ExamService exams, SnapshotService snapshots) {
        this.exams = exams;
        this.snapshots = snapshots;
    }

    @GetMapping
    @PreAuthorize("hasRole('EXAMINER')")
    List<ExamViews.ExamView> list(@AuthenticationPrincipal CurrentUser actor) {
        return exams.listOwned(actor);
    }

    @PostMapping
    @PreAuthorize("hasRole('EXAMINER')")
    @ResponseStatus(HttpStatus.CREATED)
    ExamViews.ExamView create(@AuthenticationPrincipal CurrentUser actor, @RequestBody @NotNull ExamInput input,
                              HttpServletRequest http) {
        return exams.create(actor, input, RequestOrigin.of(http));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    ExamViews.ExamView get(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return exams.get(actor, id);
    }

    /** DRAFT only. */
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView update(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                              @RequestBody @NotNull ExamInput input, HttpServletRequest http) {
        return exams.update(actor, id, input, RequestOrigin.of(http));
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView publish(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return exams.publish(actor, id, RequestOrigin.of(http));
    }

    @PostMapping("/{id}/unpublish")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView unpublish(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                                 HttpServletRequest http) {
        return exams.unpublish(actor, id, RequestOrigin.of(http));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.ExamView cancel(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return exams.cancel(actor, id, RequestOrigin.of(http));
    }

    @PutMapping("/{id}/owners")
    @PreAuthorize("hasRole('EXAMINER')")
    List<UUID> owners(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                      @Valid @RequestBody OwnersRequest request, HttpServletRequest http) {
        return exams.replaceCoOwners(actor, id, request.coOwnerIds(), RequestOrigin.of(http));
    }

    @GetMapping("/{id}/candidates")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    List<ExamViews.CandidateView> candidates(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return exams.candidates(actor, id);
    }

    @PutMapping("/{id}/candidates/{userId}/accommodation")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    ExamViews.CandidateView accommodation(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                                          @PathVariable UUID userId, @Valid @RequestBody AccommodationRequest request,
                                          HttpServletRequest http) {
        return exams.setAccommodation(actor, id, userId, request.extraMinutes(), request.extraPercent(),
                request.accessibilityMode(), request.notes(), RequestOrigin.of(http));
    }

    @GetMapping("/{id}/proctors")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    List<ExamViews.ProctorAssignmentView> proctors(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return exams.proctors(actor, id);
    }

    @PutMapping("/{id}/proctors")
    @PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
    List<ExamViews.ProctorAssignmentView> assignProctors(@AuthenticationPrincipal CurrentUser actor,
                                                         @PathVariable UUID id,
                                                         @Valid @RequestBody ProctorsRequest request,
                                                         HttpServletRequest http) {
        return exams.assignProctors(actor, id, request.assignments(), RequestOrigin.of(http));
    }

    @GetMapping("/{id}/snapshot-job")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.SnapshotJobView snapshotJob(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return snapshots.status(actor, id);
    }

    @PostMapping("/{id}/snapshot-job/retry")
    @PreAuthorize("hasRole('EXAMINER')")
    ExamViews.SnapshotJobView retrySnapshots(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                                             HttpServletRequest http) {
        return snapshots.retry(actor, id, RequestOrigin.of(http));
    }
}
