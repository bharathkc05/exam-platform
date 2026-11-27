package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.proctoring.domain.ReviewRuleViolation;
import com.examplatform.proctoring.persistence.ReviewCaseRepository;
import com.examplatform.proctoring.persistence.ReviewDao;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The human review queue (PRD REV-1..6, RES-3, §7.3). Access: ADMIN everywhere; EXAMINER for exams they own; PROCTOR
 * for candidates assigned to them. INVALIDATED needs EXAMINER or ADMIN; a PROCTOR recommending it escalates the case to
 * the exam owner. Every action is audited; none changes marks or attempt state by itself (FLG-4).
 */
@Service
public class ReviewService {

    static final int MAX_LIMIT = 100;

    private final ReviewCaseRepository cases;
    private final ReviewDao reviews;
    private final RiskFlagDao flags;
    private final RiskService risk;
    private final ReviewEvents events;
    private final AttemptQueryFacade attempts;
    private final ExamQueryFacade exams;
    private final IdentityFacade identity;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;

    ReviewService(ReviewCaseRepository cases, ReviewDao reviews, RiskFlagDao flags, RiskService risk,
                  ReviewEvents events, AttemptQueryFacade attempts, ExamQueryFacade exams, IdentityFacade identity,
                  TransactionTemplate tx, UuidV7 ids, JsonMapper json, Clock clock) {
        this.cases = cases;
        this.reviews = reviews;
        this.flags = flags;
        this.risk = risk;
        this.events = events;
        this.attempts = attempts;
        this.exams = exams;
        this.identity = identity;
        this.tx = tx;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    // ---- queue and case view (REV-2, REV-3) --------------------------------------------------------------

    public List<ReviewViews.CaseSummary> queue(CurrentUser actor, UUID examId, String status, String band, String code,
                                               UUID assignee, Integer limit) {
        return tx.execute(s -> {
            List<UUID> scope;
            if (examId != null) {
                requireExamAccess(actor, examId);
                scope = List.of(examId);
            } else {
                scope = actor.role() == Role.ADMIN ? null : exams.examsAccessibleTo(actor.userId());
            }
            int size = limit == null ? 50 : Math.max(1, Math.min(MAX_LIMIT, limit));
            List<ReviewDao.QueueRow> rows = reviews.queue(new ReviewDao.Filter(scope, upper(status), upper(band),
                    upper(code), assignee, size));
            return summaries(rows);
        });
    }

    public ReviewViews.CaseDetail detail(CurrentUser actor, UUID caseId) {
        return tx.execute(s -> {
            ReviewCase reviewCase = authorized(actor, caseId);
            return detail(reviewCase);
        });
    }

    // ---- case workflow (REV-4, REV-5, §7.3) --------------------------------------------------------------

    public ReviewViews.CaseDetail claim(CurrentUser actor, UUID caseId, RequestOrigin origin) {
        return command(actor, caseId, origin, reviewCase -> {
            reviewCase.claim(actor.userId(), clock.instant());
            events.audit(actor, ReviewEvents.CASE_CLAIMED, reviewCase, origin, null, Map.of());
        });
    }

    public ReviewViews.CaseDetail release(CurrentUser actor, UUID caseId, RequestOrigin origin) {
        return command(actor, caseId, origin, reviewCase -> {
            if (!actor.userId().equals(reviewCase.claimedBy()) && actor.role() != Role.ADMIN) {
                throw new ReviewRuleViolation("only the reviewer who claimed the case (or an admin) can release it");
            }
            reviewCase.release(clock.instant());
            events.audit(actor, ReviewEvents.CASE_RELEASED, reviewCase, origin, null, Map.of());
        });
    }

    /** REV-5: outcome with a mandatory note; a PROCTOR choosing INVALIDATED escalates to the exam owner instead. */
    public ReviewViews.CaseDetail resolve(CurrentUser actor, UUID caseId, ReviewCase.Outcome outcome, String note,
                                          RequestOrigin origin) {
        return command(actor, caseId, origin, reviewCase -> {
            Instant now = clock.instant();
            boolean mayInvalidate = mayInvalidate(actor, reviewCase.examId());
            if (outcome == ReviewCase.Outcome.INVALIDATED && !mayInvalidate) {
                if (note == null || note.isBlank()) {
                    throw new ReviewRuleViolation("a note is required");
                }
                reviewCase.escalate(actor.userId(), now);
                reviews.insertNote(ids.next(), reviewCase.id(), actor.userId(), "ESCALATION", note.strip(), now);
                events.audit(actor, ReviewEvents.CASE_ESCALATED, reviewCase, origin, note.strip(),
                        Map.of("recommended", "INVALIDATED"));
                return;
            }
            reviewCase.resolve(outcome, note, actor.userId(), mayInvalidate, now);
            events.audit(actor, ReviewEvents.CASE_RESOLVED, reviewCase, origin, note.strip(),
                    Map.of("outcome", outcome.name()));
        });
    }

    /** §7.3: ADMIN reopens a resolved case with a reason. */
    public ReviewViews.CaseDetail reopen(CurrentUser actor, UUID caseId, String reason, RequestOrigin origin) {
        if (actor.role() != Role.ADMIN) {
            throw ApiException.forbidden("Only an admin can reopen a resolved case");
        }
        requireText(reason, "A reason is required");
        return command(actor, caseId, origin, reviewCase -> {
            reviewCase.reopen(actor.userId(), clock.instant());
            reviews.insertNote(ids.next(), reviewCase.id(), actor.userId(), "NOTE", "Reopened: " + reason.strip(),
                    clock.instant());
            events.audit(actor, ReviewEvents.CASE_REOPENED, reviewCase, origin, reason.strip(), Map.of());
        });
    }

    public ReviewViews.CaseDetail addNote(CurrentUser actor, UUID caseId, String body, RequestOrigin origin) {
        requireText(body, "The note is empty");
        return command(actor, caseId, origin, reviewCase -> {
            Instant now = clock.instant();
            reviews.insertNote(ids.next(), reviewCase.id(), actor.userId(),
                    actor.role() == Role.PROCTOR ? "PROCTOR_NOTE" : "NOTE", body.strip(), now);
            reviewCase.touch(actor.userId(), now);
            events.audit(actor, ReviewEvents.NOTE_ADDED, reviewCase, origin, null, Map.of());
        });
    }

    /** REV-1: an examiner opens a case for an attempt manually. */
    public ReviewViews.CaseDetail openManually(CurrentUser actor, UUID attemptId, RequestOrigin origin) {
        return tx.execute(s -> {
            AttemptContext attempt = attempts.context(attemptId)
                    .orElseThrow(() -> ApiException.notFound("Attempt not found"));
            if (!(actor.role() == Role.ADMIN || exams.isOwner(attempt.examId(), actor.userId()))) {
                throw ApiException.notFound("Attempt not found");
            }
            ReviewCase reviewCase = risk.ensureCase(attemptId, attempt.examId(), clock.instant());
            events.audit(actor, ReviewEvents.CASE_OPENED_MANUALLY, reviewCase, origin, null, Map.of());
            return detail(reviewCase);
        });
    }

    /** REV-6: a false positive is excluded from the risk score but kept for the audit trail. */
    public ReviewViews.FlagView dismissFlag(CurrentUser actor, UUID flagId, String reason, RequestOrigin origin) {
        requireText(reason, "A reason is required");
        return tx.execute(s -> {
            RiskFlagDao.FlagRow flag = flags.find(flagId).orElseThrow(() -> ApiException.notFound("Flag not found"));
            AttemptContext attempt = attempts.context(flag.attemptId())
                    .orElseThrow(() -> ApiException.notFound("Flag not found"));
            requireCandidateAccess(actor, attempt);
            if (!flags.dismiss(flagId, actor.userId(), reason.strip())) {
                throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, "The flag is already dismissed", "DISMISSED");
            }
            risk.recompute(flag.attemptId(), flag.examId(), clock.instant());
            events.auditFlag(actor, ReviewEvents.FLAG_DISMISSED, flagId, flag.examId(), flag.attemptId(), origin,
                    reason.strip(), Map.of("code", flag.code()));
            return flagView(flags.find(flagId).orElseThrow());
        });
    }

    // ---- RES-3 -------------------------------------------------------------------------------------------

    public ReviewViews.FlagSummary flagSummary(CurrentUser actor, UUID examId) {
        return tx.execute(s -> {
            requireExamAccess(actor, examId);
            return new ReviewViews.FlagSummary(examId, flags.countsByCode(examId).stream()
                    .map(c -> new ReviewViews.CodeCount(c.code(), c.flags(), c.occurrences())).toList(),
                    reviews.casesByStatus(examId), reviews.attemptsByBand(examId));
        });
    }

    // ---- jobs --------------------------------------------------------------------------------------------

    /** REV-4: claimed cases idle for 30 minutes return to the queue. */
    public int releaseStaleClaims(Instant now) {
        int released = 0;
        for (ReviewCase stale : cases.findStaleClaims(now.minus(ReviewCase.CLAIM_TIMEOUT))) {
            try {
                Boolean done = tx.execute(s -> cases.findById(stale.id()).map(c -> {
                    boolean changed = c.releaseIfStale(now);
                    if (changed) {
                        cases.saveAndFlush(c);
                        events.auditSystem(ReviewEvents.CASE_RELEASED, c, "CLAIM_TIMEOUT");
                    }
                    return changed;
                }).orElse(false));
                if (Boolean.TRUE.equals(done)) {
                    released++;
                }
            } catch (OptimisticLockingFailureException e) {
                // a reviewer acted on it meanwhile; not stale any more
            }
        }
        return released;
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private ReviewViews.CaseDetail command(CurrentUser actor, UUID caseId, RequestOrigin origin,
                                           Consumer<ReviewCase> change) {
        try {
            return tx.execute(s -> {
                ReviewCase reviewCase = authorized(actor, caseId);
                change.accept(reviewCase);
                cases.saveAndFlush(reviewCase);
                events.publishPending(reviewCase);
                return detail(reviewCase);
            });
        } catch (ReviewRuleViolation e) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(), currentStatus(caseId));
        } catch (OptimisticLockingFailureException e) {
            throw ApiException.conflict(ErrorCodes.CONCURRENT_MODIFICATION, "The case changed concurrently; refresh",
                    currentStatus(caseId));
        }
    }

    private String currentStatus(UUID caseId) {
        return tx.execute(s -> cases.findById(caseId).map(c -> c.status().name()).orElse(null));
    }

    private ReviewCase authorized(CurrentUser actor, UUID caseId) {
        ReviewCase reviewCase = cases.findById(caseId).orElseThrow(() -> ApiException.notFound("Case not found"));
        AttemptContext attempt = attempts.context(reviewCase.attemptId())
                .orElseThrow(() -> ApiException.notFound("Case not found"));
        requireCandidateAccess(actor, attempt);
        return reviewCase;
    }

    private void requireCandidateAccess(CurrentUser actor, AttemptContext attempt) {
        boolean allowed = switch (actor.role()) {
            case ADMIN -> true;
            case EXAMINER -> exams.isOwner(attempt.examId(), actor.userId());
            case PROCTOR -> exams.isAssignedProctor(attempt.examId(), actor.userId(), attempt.userId());
            case STUDENT -> false;
        };
        if (!allowed) {
            throw ApiException.notFound("Case not found");
        }
    }

    private void requireExamAccess(CurrentUser actor, UUID examId) {
        boolean allowed = switch (actor.role()) {
            case ADMIN -> true;
            case EXAMINER -> exams.isOwner(examId, actor.userId());
            case PROCTOR -> exams.isAssignedProctor(examId, actor.userId(), null);
            case STUDENT -> false;
        };
        if (!allowed) {
            throw ApiException.notFound("Exam not found");
        }
    }

    private boolean mayInvalidate(CurrentUser actor, UUID examId) {
        return actor.role() == Role.ADMIN || (actor.role() == Role.EXAMINER && exams.isOwner(examId, actor.userId()));
    }

    private List<ReviewViews.CaseSummary> summaries(List<ReviewDao.QueueRow> rows) {
        Map<UUID, UUID> userByAttempt = new HashMap<>();
        rows.forEach(r -> attempts.context(r.attemptId()).ifPresent(c -> userByAttempt.put(r.attemptId(), c.userId())));
        Map<UUID, UserSummary> users = identity.summaries(Set.copyOf(userByAttempt.values())).stream()
                .collect(Collectors.toMap(UserSummary::id, Function.identity()));
        Map<UUID, String> titles = new HashMap<>();
        return rows.stream().map(r -> {
            UserSummary user = users.get(userByAttempt.get(r.attemptId()));
            String title = titles.computeIfAbsent(r.examId(), id -> exams.title(id).orElse(null));
            return new ReviewViews.CaseSummary(r.caseId(), r.attemptId(), r.examId(), title,
                    user == null ? null : user.fullName(), user == null ? null : user.externalId(), r.status(), r.band(),
                    r.flagCount(), r.score(), r.submittedAt(), r.claimedBy(), r.escalated(), r.outcome());
        }).toList();
    }

    private ReviewViews.CaseDetail detail(ReviewCase reviewCase) {
        int score = reviews.risk(reviewCase.attemptId()).map(ReviewDao.Risk::score).orElse(0);
        ReviewDao.QueueRow row = new ReviewDao.QueueRow(reviewCase.id(), reviewCase.attemptId(), reviewCase.examId(),
                reviewCase.status().name(), reviewCase.band().name(), reviewCase.flagCount(), score,
                reviewCase.submittedAt(), reviewCase.claimedBy(), reviewCase.escalated(),
                reviewCase.outcome() == null ? null : reviewCase.outcome().name(), reviewCase.createdAt());
        ReviewViews.CaseSummary summary = summaries(List.of(row)).getFirst();
        String state = attempts.context(reviewCase.attemptId()).map(AttemptContext::state).orElse(null);
        return new ReviewViews.CaseDetail(summary, state, null, reviewCase.resolvedAt(), reviewCase.resolvedBy(),
                reviewCase.outcomeNote(), flags.forAttempt(reviewCase.attemptId()).stream().map(this::flagView).toList(),
                reviews.notes(reviewCase.id()).stream()
                        .map(n -> new ReviewViews.NoteView(n.id(), n.authorId(), n.kind(), n.body(), n.at())).toList());
    }

    private ReviewViews.FlagView flagView(RiskFlagDao.FlagRow f) {
        return new ReviewViews.FlagView(f.id(), f.code(), f.severity(), f.weight(), f.source(), f.clientTime(),
                f.receivedAt(), f.durationMs(), f.occurrences(), json.readTree(f.detailsJson()), f.evidenceMissing(),
                f.dismissed(), f.dismissedBy(), f.dismissedReason());
    }

    private static String upper(String value) {
        return value == null || value.isBlank() ? null : value.strip().toUpperCase(Locale.ROOT);
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, message);
        }
    }
}
