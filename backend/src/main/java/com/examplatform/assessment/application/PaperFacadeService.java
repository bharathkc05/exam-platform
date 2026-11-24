package com.examplatform.assessment.application;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperNotPublishableException;
import com.examplatform.assessment.api.PaperSummary;
import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.PaperResolver;
import com.examplatform.assessment.domain.paper.QuestionRef;
import com.examplatform.assessment.persistence.AssessmentQueries;
import com.examplatform.assessment.persistence.PaperRepository;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Implements {@link PaperFacade} for delivery (ARCHITECTURE §2.5). */
@Service
@Transactional
class PaperFacadeService implements PaperFacade {

    private final PaperRepository papers;
    private final PaperInspector inspector;
    private final AssessmentQueries queries;
    private final AssessmentAudit audit;
    private final Clock clock;

    PaperFacadeService(PaperRepository papers, PaperInspector inspector, AssessmentQueries queries,
                       AssessmentAudit audit, Clock clock) {
        this.papers = papers;
        this.inspector = inspector;
        this.queries = queries;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PaperSummary> summary(UUID paperId) {
        return papers.findById(paperId).map(PaperFacadeService::summaryOf);
    }

    @Override
    @Transactional(readOnly = true)
    public PaperValidation validateForPublish(UUID paperId) {
        return inspector.validate(find(paperId));
    }

    /** PRD EXM-4 / AD-14: materializes every pool's candidate set, then freezes. Idempotent. */
    @Override
    public PaperSummary freeze(UUID paperId) {
        ExamPaper paper = find(paperId);
        if (paper.isFrozen()) {
            return summaryOf(paper);
        }
        PaperValidation validation = inspector.validate(paper);
        if (!validation.valid()) {
            throw new PaperNotPublishableException(validation);
        }
        for (Map.Entry<UUID, List<QuestionRef>> pool : inspector.liveCandidates(paper).entrySet()) {
            queries.insertPoolMembers(pool.getKey(), pool.getValue().stream().map(QuestionRef::versionId).toList());
        }
        paper.freeze(clock.instant());
        audit.bySystem(AssessmentAudit.PAPER_FROZEN, AssessmentAudit.PAPER, paper.id(),
                Map.of("itemCount", paper.itemCount(), "totalMarks", paper.totalMarks().toPlainString()));
        return summaryOf(paper);
    }

    @Override
    @Transactional(readOnly = true)
    public ResolvedPaper resolveForAttempt(UUID paperId, long seed) {
        ExamPaper paper = find(paperId);
        if (!paper.isFrozen()) {
            throw new IllegalStateException("paper " + paperId + " is not frozen");
        }
        return PaperResolver.resolve(paper, inspector.fixedRefs(paper), inspector.frozenCandidates(paper), seed);
    }

    private ExamPaper find(UUID paperId) {
        return papers.findById(paperId).orElseThrow(() -> new IllegalArgumentException("unknown paper " + paperId));
    }

    private static PaperSummary summaryOf(ExamPaper paper) {
        return new PaperSummary(paper.id(), paper.title(), paper.ownerId(), paper.status(), paper.sections().size(),
                paper.itemCount(), paper.totalMarks());
    }
}
