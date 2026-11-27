package com.examplatform.delivery.application;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.delivery.domain.attempt.SnapshotBuilder;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ExamRosterDao;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Paper snapshot generation (PRD SNP-1..3, SNP-6, EXM-6; ARCHITECTURE §4.1). From
 * {@code entryOpensAt − snapshotLeadMinutes} every candidate gets exactly one snapshot: pinned versions, order and
 * opaque option IDs, with a recorded seed. Each attempt is its own transaction, so one failure never blocks the
 * others; failures are recorded with reasons and wait for the examiner's retry. Re-running is idempotent.
 */
@Service
public class SnapshotService {

    static final int BATCH = 50;
    private static final Duration CACHE_MARGIN = Duration.ofHours(2);
    private static final Logger log = LoggerFactory.getLogger(SnapshotService.class);

    private final ExamRepository exams;
    private final ExamRosterDao roster;
    private final AttemptSnapshotDao attempts;
    private final EligibilityService eligibility;
    private final ExamService examService;
    private final PaperFacade papers;
    private final QuestionContentFacade content;
    private final SnapshotStore store;
    private final DeliveryEvents events;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final SecureRandom random = new SecureRandom();

    SnapshotService(ExamRepository exams, ExamRosterDao roster, AttemptSnapshotDao attempts,
                    EligibilityService eligibility, ExamService examService, PaperFacade papers,
                    QuestionContentFacade content, SnapshotStore store, DeliveryEvents events, TransactionTemplate tx,
                    JsonMapper json) {
        this.exams = exams;
        this.roster = roster;
        this.attempts = attempts;
        this.eligibility = eligibility;
        this.examService = examService;
        this.papers = papers;
        this.content = content;
        this.store = store;
        this.events = events;
        this.tx = tx;
        this.json = json;
    }

    /** One job pass over every exam whose snapshot window has begun and that still accepts candidates. */
    public void generateDue(Instant now) {
        for (Exam exam : exams.findAcceptingCandidates(List.of(ExamStatus.SCHEDULED, ExamStatus.OPEN), now)) {
            if (!now.isBefore(exam.snapshotsStartAt())) {
                try {
                    generateFor(exam.id(), now);
                } catch (RuntimeException e) {
                    log.error("Snapshot generation pass failed for exam {}", exam.id(), e);
                }
            }
        }
    }

    /** Syncs eligibility (PRD EXM-6) and snapshots every attempt that lacks one. Returns snapshots created. */
    public int generateFor(UUID examId, Instant now) {
        Exam started = tx.execute(s -> {
            Exam exam = exams.findById(examId).orElseThrow();
            if (!exam.acceptsCandidates()) {
                return null;
            }
            eligibility.materialize(exam, now);
            if (!attempts.attemptsNeedingSnapshot(examId, 1).isEmpty()
                    && exam.snapshotJobStatus() != Exam.SnapshotJobStatus.RUNNING) {
                exam.snapshotsRunning();
            }
            return exam;
        });
        if (started == null) {
            return 0;
        }
        Duration cacheTtl = Duration.between(now, started.window().hardCloseAt()
                .plusSeconds(roster.maxExtraSeconds(examId)).plus(CACHE_MARGIN));
        Set<UUID> viewsCached = new HashSet<>();
        int created = 0;
        while (true) {
            List<AttemptSnapshotDao.AttemptRef> batch = attempts.attemptsNeedingSnapshot(examId, BATCH);
            if (batch.isEmpty()) {
                break;
            }
            for (AttemptSnapshotDao.AttemptRef attempt : batch) {
                try {
                    if (generateOne(started, attempt, now, cacheTtl, viewsCached)) {
                        created++;
                    }
                } catch (RuntimeException e) {
                    String reason = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                    log.warn("Snapshot failed for attempt {} of exam {}: {}", attempt.attemptId(), examId, reason);
                    tx.executeWithoutResult(s -> attempts.recordFailure(attempt.attemptId(), examId, reason, now));
                }
            }
        }
        finish(examId);
        return created;
    }

    /**
     * PRD F22: one candidate's snapshot, on demand from the System Check. Only that attempt is touched: no eligibility
     * sync and no exam status change, so early checks (up to an hour before T0) never run the whole exam's job in a
     * web request or contend on the exam row. Everyone else is still generated by the job at T0 − lead.
     *
     * @return true if this call created the snapshot
     */
    public boolean generateForAttempt(UUID examId, UUID attemptId, UUID userId, Instant now) {
        Exam exam = tx.execute(s -> exams.findById(examId).filter(Exam::acceptsCandidates).orElse(null));
        if (exam == null) {
            return false;
        }
        Duration cacheTtl = Duration.between(now, exam.window().hardCloseAt()
                .plusSeconds(roster.maxExtraSeconds(examId)).plus(CACHE_MARGIN));
        return generateOne(exam, new AttemptSnapshotDao.AttemptRef(attemptId, userId), now, cacheTtl, new HashSet<>());
    }

    private boolean generateOne(Exam exam, AttemptSnapshotDao.AttemptRef attempt, Instant now, Duration cacheTtl,
                                Set<UUID> viewsCached) {
        long seed = random.nextLong();
        ResolvedPaper resolved = papers.resolveForAttempt(exam.paperId(), seed);
        SnapshotContent snapshot = SnapshotBuilder.build(resolved, random);
        Boolean inserted = tx.execute(s -> attempts.insertSnapshot(attempt.attemptId(), exam.id(), seed,
                json.writeValueAsString(snapshot), now));
        if (!Boolean.TRUE.equals(inserted)) {
            return false; // created concurrently by another pass; the stored one wins (PRD SNP-3)
        }
        store.cacheSnapshot(attempt.attemptId(), snapshot, cacheTtl);
        List<UUID> missing = snapshot.questionVersionIds().stream().filter(viewsCached::add).toList();
        if (!missing.isEmpty()) {
            content.studentViews(missing).forEach(store::cacheQuestionView);
        }
        return true;
    }

    private void finish(UUID examId) {
        try {
            tx.executeWithoutResult(s -> {
                Exam exam = exams.findById(examId).orElseThrow();
                boolean done = attempts.attemptsNeedingSnapshot(examId, 1).isEmpty();
                if (done && exam.snapshotJobStatus() == Exam.SnapshotJobStatus.RUNNING) {
                    boolean anyFailure = !attempts.failures(examId).isEmpty();
                    exam.snapshotsFinished(anyFailure);
                    events.auditSystem(DeliveryEvents.SNAPSHOTS_GENERATED, exam, Map.of(
                            "generated", attempts.snapshotCount(examId),
                            "failed", attempts.failures(examId).size()));
                }
            });
        } catch (OptimisticLockingFailureException e) {
            log.debug("Exam {} changed concurrently; snapshot status is settled on the next pass", examId);
        }
    }

    /** PRD SNP-3: progress (generated / total) and failures with reasons. */
    public ExamViews.SnapshotJobView status(CurrentUser actor, UUID examId) {
        Exam exam = tx.execute(s -> examService.requireOwned(examId, actor));
        List<ExamViews.SnapshotFailure> failures = attempts.failures(examId).stream()
                .map(f -> new ExamViews.SnapshotFailure(f.attemptId(), f.userId(), f.reason(), f.failures(),
                        f.lastFailedAt()))
                .toList();
        return new ExamViews.SnapshotJobView(exam.snapshotJobStatus(), exam.snapshotsStartAt(),
                attempts.attemptCount(examId), attempts.snapshotCount(examId), failures.size(), failures);
    }

    /** PRD SNP-3: clears recorded failures; the next pass (at most a minute away) retries those candidates. */
    public ExamViews.SnapshotJobView retry(CurrentUser actor, UUID examId, RequestOrigin origin) {
        tx.executeWithoutResult(s -> {
            Exam exam = examService.requireOwned(examId, actor);
            int cleared = attempts.clearFailures(examId);
            if (cleared > 0 && exam.snapshotJobStatus() == Exam.SnapshotJobStatus.PARTIAL_FAILURE) {
                exam.snapshotsRunning();
            }
            events.audit(actor, DeliveryEvents.SNAPSHOT_RETRY, exam, origin, Map.of("cleared", cleared));
        });
        return status(actor, examId);
    }
}
