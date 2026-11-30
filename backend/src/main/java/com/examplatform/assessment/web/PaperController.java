package com.examplatform.assessment.web;

import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.application.PaperInput;
import com.examplatform.assessment.application.PaperService;
import com.examplatform.assessment.application.PaperView;
import com.examplatform.shared.security.CurrentUser;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Papers (PRD PAP-1..4, EXM-4; ARCHITECTURE §6.2 assessment). Visible to their owner only. */
@RestController
@RequestMapping("/api/papers")
@PreAuthorize("hasRole('EXAMINER')")
class PaperController {

    private final PaperService papers;

    PaperController(PaperService papers) {
        this.papers = papers;
    }

    @GetMapping
    List<PaperView> list(@AuthenticationPrincipal CurrentUser actor) {
        return papers.list(actor);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    PaperView create(@AuthenticationPrincipal CurrentUser actor, @RequestBody @NotNull PaperInput input) {
        return papers.create(actor, input);
    }

    @GetMapping("/{id}")
    PaperView get(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return papers.get(actor, id);
    }

    @PutMapping("/{id}")
    PaperView update(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                     @RequestBody @NotNull PaperInput input) {
        return papers.update(actor, id, input);
    }

    /** PRD PAP-5: hide from the list and the exam form. */
    @PostMapping("/{id}/archive")
    PaperView archive(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return papers.archive(actor, id, RequestOrigin.of(http));
    }

    @PostMapping("/{id}/restore")
    PaperView restore(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return papers.restore(actor, id, RequestOrigin.of(http));
    }

    /** PRD PAP-5: permanent, DRAFT papers only (409 PAPER_FROZEN for a paper a published exam uses). */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        papers.delete(actor, id, RequestOrigin.of(http));
    }

    /** Pool sufficiency and reference report (PRD PAP-2, EXM-4). */
    @PostMapping("/{id}/validate")
    PaperValidation validate(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id) {
        return papers.validate(actor, id);
    }
}
