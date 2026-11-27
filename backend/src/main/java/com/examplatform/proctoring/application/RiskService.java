package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.proctoring.domain.Band;
import com.examplatform.proctoring.domain.FlagCode;
import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.proctoring.domain.RiskScorer;
import com.examplatform.proctoring.persistence.ReviewCaseRepository;
import com.examplatform.proctoring.persistence.ReviewDao;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.ids.UuidV7;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recomputes an attempt's risk from its flags (PRD FLG-3) and keeps its review case in step (REV-1): a case opens at
 * MEDIUM or above or on any CRITICAL flag, and an existing case tracks band and flag count. Scores never touch marks
 * or attempt state (FLG-4).
 */
@Service
public class RiskService {

    private static final Logger log = LoggerFactory.getLogger(RiskService.class);

    private final RiskFlagDao flags;
    private final ReviewDao reviews;
    private final ReviewCaseRepository cases;
    private final AttemptQueryFacade attempts;
    private final ReviewEvents events;
    private final UuidV7 ids;

    RiskService(RiskFlagDao flags, ReviewDao reviews, ReviewCaseRepository cases, AttemptQueryFacade attempts,
                ReviewEvents events, UuidV7 ids) {
        this.flags = flags;
        this.reviews = reviews;
        this.cases = cases;
        this.attempts = attempts;
        this.events = events;
        this.ids = ids;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public RiskScorer.Assessment recompute(UUID attemptId, UUID examId, Instant now) {
        List<RiskFlagDao.FlagRow> rows = flags.forAttempt(attemptId);
        List<RiskScorer.ScoredFlag> scored = rows.stream()
                .flatMap(r -> parse(r.code()).map(code -> new RiskScorer.ScoredFlag(code, r.occurrences(), r.dismissed())).stream())
                .toList();
        RiskScorer.Assessment assessment = RiskScorer.assess(scored);
        reviews.upsertRisk(attemptId, examId, assessment.score(), assessment.band().name(), assessment.criticalCount(), now);
        int active = (int) rows.stream().filter(r -> !r.dismissed()).count();
        Optional<ReviewCase> existing = cases.findByAttemptId(attemptId);
        if (existing.isPresent()) {
            ReviewCase reviewCase = existing.get();
            if (reviewCase.status() != ReviewCase.Status.RESOLVED) {
                reviewCase.refresh(assessment.band(), active, now);
            }
            events.publishPending(reviewCase);
        } else if (RiskScorer.needsReview(assessment)) {
            open(attemptId, examId, assessment, active, now);
        }
        return assessment;
    }

    /** Opens a case if none exists (REV-1 thresholds, termination, or an examiner's request). */
    @Transactional(propagation = Propagation.MANDATORY)
    public ReviewCase ensureCase(UUID attemptId, UUID examId, Instant now) {
        return cases.findByAttemptId(attemptId).orElseGet(() -> {
            ReviewDao.Risk risk = reviews.risk(attemptId).orElse(null);
            RiskScorer.Assessment assessment = risk == null
                    ? RiskScorer.assess(List.of())
                    : new RiskScorer.Assessment(risk.score(), Band.valueOf(risk.band()),
                            risk.criticalCount());
            int active = (int) flags.forAttempt(attemptId).stream().filter(r -> !r.dismissed()).count();
            return open(attemptId, examId, assessment, active, now);
        });
    }

    private ReviewCase open(UUID attemptId, UUID examId, RiskScorer.Assessment assessment, int flagCount, Instant now) {
        Instant submittedAt = attempts.context(attemptId).map(c -> c.submittedAt()).orElse(null);
        ReviewCase reviewCase = cases.saveAndFlush(ReviewCase.open(ids.next(), attemptId, examId, assessment.band(),
                flagCount, submittedAt, now));
        events.publishPending(reviewCase);
        return reviewCase;
    }

    private static Optional<FlagCode> parse(String code) {
        try {
            return Optional.of(FlagCode.valueOf(code));
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring unknown flag code {} in risk scoring", code);
            return Optional.empty();
        }
    }
}
