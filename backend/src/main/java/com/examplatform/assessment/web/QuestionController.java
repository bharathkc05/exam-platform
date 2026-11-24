package com.examplatform.assessment.web;

import com.examplatform.assessment.application.QuestionInput;
import com.examplatform.assessment.application.QuestionService;
import com.examplatform.assessment.application.QuestionView;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Question versions (PRD QB-3, QB-4, QB-7; ARCHITECTURE §6.2 assessment). */
@RestController
@RequestMapping("/api/questions")
@PreAuthorize("hasRole('EXAMINER')")
class QuestionController {

    private final QuestionService questions;

    QuestionController(QuestionService questions) {
        this.questions = questions;
    }

    @GetMapping("/{id}")
    QuestionView get(@PathVariable UUID id) {
        return questions.get(id);
    }

    /** DRAFT only; 409 QUESTION_NOT_DRAFT for published versions. */
    @PutMapping("/{id}")
    QuestionView update(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                        @RequestBody @NotNull QuestionInput input) {
        return questions.updateDraft(actor, id, input);
    }

    @PostMapping("/{id}/publish")
    QuestionView publish(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return questions.publish(actor, id, RequestOrigin.of(http));
    }

    @PostMapping("/{id}/archive")
    QuestionView archive(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id, HttpServletRequest http) {
        return questions.archive(actor, id, RequestOrigin.of(http));
    }

    /** 201 with a new draft version, or 200 with the lineage's already-open draft. */
    @PostMapping("/lineage/{lineageId}/drafts")
    ResponseEntity<QuestionView> newDraft(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID lineageId) {
        QuestionService.DraftResult result = questions.newDraftVersion(actor, lineageId);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.question());
    }

    @GetMapping("/lineage/{lineageId}")
    List<QuestionView> versions(@PathVariable UUID lineageId) {
        return questions.versions(lineageId);
    }

    @GetMapping("/{id}/preview")
    QuestionService.Preview preview(@PathVariable UUID id, @RequestParam(required = false) Long seed) {
        return questions.preview(id, seed);
    }
}
