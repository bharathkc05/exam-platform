package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.attempt.DeadlinePolicy;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.shared.ids.UuidV7;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Server-side timers (PRD ATT-5, ATT-3, LIV-4, F7; ARCHITECTURE §7.1): auto-submit at the deadline, section expiry
 * after the save grace, and auto-resume after maxPauseMinutes. Rows are claimed with {@code FOR UPDATE SKIP LOCKED},
 * so every node can run these; transitions still go through the aggregate. A race lost to a candidate or proctor
 * command is dropped and retried on the next tick.
 */
@Service
public class AttemptTimekeeper {

    static final int BATCH = 100;
    private static final Logger log = LoggerFactory.getLogger(AttemptTimekeeper.class);

    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final AttemptRuntimeDao dao;
    private final SnapshotStore store;
    private final AttemptEvents events;
    private final AttemptSessions sessions;
    private final Receipts receipts;
    private final TransactionTemplate tx;
    private final UuidV7 ids;

    AttemptTimekeeper(AttemptRepository attempts, ExamRepository exams, AttemptRuntimeDao dao, SnapshotStore store,
                      AttemptEvents events, AttemptSessions sessions, Receipts receipts, TransactionTemplate tx,
                      UuidV7 ids) {
        this.attempts = attempts;
        this.exams = exams;
        this.dao = dao;
        this.store = store;
        this.events = events;
        this.sessions = sessions;
        this.receipts = receipts;
        this.tx = tx;
        this.ids = ids;
    }

    /** PRD ATT-5: IN_PROGRESS → AUTO_SUBMITTED for every attempt past its deadline. Returns the count. */
    public int autoSubmitDue(Instant now) {
        return drain(() -> attempts.lockDueForAutoSubmit(now, BATCH), (attempt, ended) -> {
            attempt.autoSubmit(receipts.next(), now);
            events.publishPending(attempt);
            events.auditSystem(AttemptEvents.ATTEMPT_AUTO_SUBMITTED, attempt, "DEADLINE",
                    Map.of("receiptId", attempt.receiptId()));
            ended.add(attempt);
        });
    }

    /**
     * PRD ATT-3, F18: a section whose timer ran out (plus the save grace) locks and the next one opens; when it was
     * the final section, the attempt is auto-submitted.
     */
    public int expireSections(Instant now) {
        return drain(() -> attempts.lockExpiredSections(now.minus(DeadlinePolicy.SAVE_GRACE), BATCH),
                (attempt, ended) -> {
                    SnapshotContent snapshot = store.snapshot(attempt.id()).orElseThrow();
                    if (attempt.currentSection() < snapshot.sections().size()) {
                        Exam exam = exams.findById(attempt.examId()).orElseThrow();
                        AttemptService.advance(attempt, exam, snapshot, now);
                        events.auditSystem(AttemptEvents.SECTION_ADVANCED, attempt, "SECTION_TIME_UP",
                                Map.of("to", attempt.currentSection()));
                    } else {
                        attempt.finishFinalSection(snapshot.sections().size(), receipts.next(), now);
                        events.publishPending(attempt);
                        events.auditSystem(AttemptEvents.ATTEMPT_AUTO_SUBMITTED, attempt, "FINAL_SECTION_TIME_UP",
                                Map.of("receiptId", attempt.receiptId()));
                        ended.add(attempt);
                    }
                });
    }

    /** PRD LIV-4, F15: a pause longer than maxPauseMinutes resumes on its own; the paused time is added back. */
    public int autoResume(Instant now) {
        return drain(() -> attempts.lockPausedBeyondMax(now, BATCH), (attempt, ended) -> {
            Duration paused = attempt.resume(null, "AUTO_RESUME", now);
            dao.insertTimeAdjustment(ids.next(), attempt.id(), "AUTO_RESUME", paused.toSeconds(), "maxPauseMinutes",
                    null, now);
            events.publishPending(attempt);
            events.auditSystem(AttemptEvents.ATTEMPT_AUTO_RESUMED, attempt, "AUTO_RESUME",
                    Map.of("pausedSeconds", paused.toSeconds(), "deadline", attempt.deadlineAt().toString()));
        });
    }

    /** Claims batches until none is left; each batch commits on its own. */
    private int drain(Supplier<List<ExamAttempt>> claim,
                      BiConsumer<ExamAttempt, List<ExamAttempt>> apply) {
        int total = 0;
        while (true) {
            List<ExamAttempt> ended = new ArrayList<>();
            Integer processed;
            try {
                processed = tx.execute(s -> {
                    List<ExamAttempt> batch = claim.get();
                    batch.forEach(attempt -> apply.accept(attempt, ended));
                    attempts.flush();
                    return batch.size();
                });
            } catch (OptimisticLockingFailureException e) {
                log.debug("Timer lost a race to a concurrent command; retrying next tick");
                return total;
            }
            ended.forEach(attempt -> sessions.ended(attempt.id(), attempt.activeSessionId()));
            total += processed == null ? 0 : processed;
            if (processed == null || processed < BATCH) {
                return total;
            }
        }
    }
}
