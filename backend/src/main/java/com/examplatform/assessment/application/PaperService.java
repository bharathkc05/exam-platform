package com.examplatform.assessment.application;

import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.PaperSpec;
import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import com.examplatform.assessment.persistence.PaperRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.shared.web.ValidationFailedException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paper authoring (PRD PAP-1..4). A paper belongs to the examiner who created it; others see 404. Saving runs the
 * publish checks too, so FIXED references and pool sufficiency are guaranteed at creation (PRD PAP-2).
 */
@Service
public class PaperService {

    private final PaperRepository papers;
    private final PaperInspector inspector;
    private final AssessmentAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    PaperService(PaperRepository papers, PaperInspector inspector, AssessmentAudit audit, UuidV7 ids, Clock clock) {
        this.papers = papers;
        this.inspector = inspector;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** PRD PAP-5: hides the paper from the list and the exam form; exams that use it are unaffected. */
    @Transactional
    public PaperView archive(CurrentUser actor, UUID paperId, RequestOrigin origin) {
        ExamPaper paper = requireOwned(paperId, actor);
        paper.archive(clock.instant());
        audit.byUser(actor, AssessmentAudit.PAPER_ARCHIVED, AssessmentAudit.PAPER, paper.id(), origin, Map.of());
        return AssessmentMapping.toView(paper);
    }

    @Transactional
    public PaperView restore(CurrentUser actor, UUID paperId, RequestOrigin origin) {
        ExamPaper paper = requireOwned(paperId, actor);
        paper.restore();
        audit.byUser(actor, AssessmentAudit.PAPER_RESTORED, AssessmentAudit.PAPER, paper.id(), origin, Map.of());
        return AssessmentMapping.toView(paper);
    }

    /**
     * PRD PAP-5: permanently deletes a DRAFT paper. A frozen paper belongs to a published exam and is never deleted;
     * a draft exam that still points at a deleted draft paper cannot be published until another paper is chosen.
     */
    @Transactional
    public void delete(CurrentUser actor, UUID paperId, RequestOrigin origin) {
        ExamPaper paper = requireOwned(paperId, actor);
        if (paper.isFrozen()) {
            throw ApiException.conflict(ErrorCodes.PAPER_FROZEN,
                    "This paper is used by a published exam, so it cannot be deleted. Archive it instead to hide it.",
                    paper.status().name());
        }
        papers.delete(paper);
        audit.byUser(actor, AssessmentAudit.PAPER_DELETED, AssessmentAudit.PAPER, paperId, origin, Map.of("title", paper.title()));
    }

    @Transactional
    public PaperView create(CurrentUser actor, PaperInput input) {
        PaperSpec spec = AssessmentMapping.toSpec(input);
        ExamPaper paper;
        try {
            paper = ExamPaper.create(ids.next(), actor.userId(), spec, ids::next, clock.instant());
        } catch (AssessmentRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
        requireValid(inspector.validate(paper));
        papers.save(paper);
        return AssessmentMapping.toView(paper);
    }

    /** Replaces the whole structure of a DRAFT paper; frozen papers are immutable (PRD EXM-4). */
    @Transactional
    public PaperView update(CurrentUser actor, UUID paperId, PaperInput input) {
        ExamPaper paper = requireOwned(paperId, actor);
        if (paper.isFrozen()) {
            throw ApiException.conflict(ErrorCodes.PAPER_FROZEN,
                    "The paper is used by a published exam and can no longer change", paper.status().name());
        }
        PaperSpec spec = AssessmentMapping.toSpec(input);
        try {
            paper.restructure(spec, ids::next);
        } catch (AssessmentRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
        requireValid(inspector.validate(paper));
        return AssessmentMapping.toView(paper);
    }

    /** PRD PAP-2 / EXM-4: re-runs the checks, e.g. after questions were archived. */
    @Transactional(readOnly = true)
    public PaperValidation validate(CurrentUser actor, UUID paperId) {
        return inspector.validate(requireOwned(paperId, actor));
    }

    @Transactional(readOnly = true)
    public PaperView get(CurrentUser actor, UUID paperId) {
        return AssessmentMapping.toView(requireOwned(paperId, actor));
    }

    @Transactional(readOnly = true)
    public List<PaperView> list(CurrentUser actor) {
        return papers.findAllByOwnerIdOrderByCreatedAtDesc(actor.userId()).stream()
                .map(AssessmentMapping::toView).toList();
    }

    private ExamPaper requireOwned(UUID paperId, CurrentUser actor) {
        return papers.findById(paperId)
                .filter(paper -> paper.isOwnedBy(actor.userId()))
                .orElseThrow(() -> ApiException.notFound("Paper not found"));
    }

    private static void requireValid(PaperValidation validation) {
        if (!validation.valid()) {
            throw new ValidationFailedException("Paper is not valid", validation.problems().stream()
                    .map(p -> new ValidationFailedException.FieldError(path(p), p.message()))
                    .toList());
        }
    }

    private static String path(PaperValidation.Problem problem) {
        if (problem.sectionOrdinal() == null) {
            return "sections";
        }
        return "sections[" + (problem.sectionOrdinal() - 1) + "]"
                + (problem.itemOrdinal() == null ? "" : ".items[" + (problem.itemOrdinal() - 1) + "]");
    }
}
