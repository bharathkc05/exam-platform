package com.examplatform.delivery.application;

import com.examplatform.assessment.api.Answer;
import com.examplatform.assessment.api.GradingFacade;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.DeadlinePolicy;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ScoreDao;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Grading orchestration (PRD GRD-1..4, GRD-6; ARCHITECTURE §2.5 {@code delivery-grading}). An ended attempt moves to
 * GRADING, every snapshot item is graded through {@link GradingFacade} (keys never leave assessment), item scores and
 * the total are stored with a score-history entry, and the attempt moves to GRADED. Triggered by the lifecycle event
 * and by a sweep job, so a missed or early event (auto-submit grace) is caught on the next sweep.
 */
@Service
public class GradingOrchestrator {

    static final String GROUP = "delivery-grading";
    static final String INITIAL = "INITIAL_GRADING";
    private static final Logger log = LoggerFactory.getLogger(GradingOrchestrator.class);

    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final AttemptRuntimeDao answers;
    private final ScoreDao scores;
    private final SnapshotStore snapshots;
    private final GradingFacade grading;
    private final AttemptEvents events;
    private final ProcessedEventGuard guard;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;

    GradingOrchestrator(AttemptRepository attempts, ExamRepository exams, AttemptRuntimeDao answers, ScoreDao scores,
                        SnapshotStore snapshots, GradingFacade grading, AttemptEvents events, ProcessedEventGuard guard,
                        TransactionTemplate tx, UuidV7 ids, JsonMapper json, Clock clock) {
        this.attempts = attempts;
        this.exams = exams;
        this.answers = answers;
        this.scores = scores;
        this.snapshots = snapshots;
        this.grading = grading;
        this.events = events;
        this.guard = guard;
        this.tx = tx;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    /** {@code delivery-grading}: dedupes, then grades if the attempt is due (failures are left to the sweep). */
    public void onLifecycle(EventEnvelope<AttemptLifecycleEvent> envelope) {
        Boolean first = tx.execute(s -> guard.firstTime(GROUP, envelope.eventId()));
        if (Boolean.TRUE.equals(first) && envelope.payload().kind().endsAttempt()) {
            try {
                gradeIfDue(envelope.payload().attemptId(), clock.instant());
            } catch (RuntimeException e) {
                log.warn("Grading attempt {} failed; the sweep retries", envelope.payload().attemptId(), e);
            }
        }
    }

    /** The sweep (every 5 s on every node). Returns the number of attempts graded. */
    public int gradeDue(Instant now) {
        int graded = 0;
        for (UUID attemptId : scores.dueForGrading(now, DeadlinePolicy.SAVE_GRACE, 100)) {
            try {
                if (gradeIfDue(attemptId, now)) {
                    graded++;
                }
            } catch (RuntimeException e) {
                log.warn("Grading attempt {} failed; retrying on the next sweep", attemptId, e);
            }
        }
        return graded;
    }

    /** @return whether the attempt was graded now */
    public boolean gradeIfDue(UUID attemptId, Instant now) {
        try {
            return Boolean.TRUE.equals(tx.execute(s -> attempts.lockForGrading(attemptId)
                    .filter(attempt -> due(attempt, now))
                    .map(attempt -> {
                        attempt.beginGrading(now);
                        grade(attempt, null, INITIAL, now);
                        return true;
                    }).orElse(false)));
        } catch (OptimisticLockingFailureException e) {
            log.debug("Attempt {} was graded concurrently", attemptId);
            return false;
        }
    }

    /**
     * GRD-6: re-scores a GRADED attempt (regrade or accepted late answer) in the caller's transaction, recording the
     * old and new total with the reason and actor.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void regrade(ExamAttempt attempt, UUID actorId, String reason, Instant now) {
        attempt.reopenForRegrade(actorId, reason, now);
        grade(attempt, actorId, reason, now);
    }

    private static boolean due(ExamAttempt attempt, Instant now) {
        AttemptState state = attempt.state();
        if (state != AttemptState.SUBMITTED && state != AttemptState.AUTO_SUBMITTED && state != AttemptState.TERMINATED) {
            return false;
        }
        // An attempt auto-submitted at its deadline still accepts in-flight saves until deadline + grace (SAV-5).
        boolean autoAtDeadline = state == AttemptState.AUTO_SUBMITTED && attempt.submittedAt() != null
                && !attempt.submittedAt().isBefore(attempt.deadlineAt());
        return !autoAtDeadline || !DeadlinePolicy.withinGrace(now, attempt.deadlineAt());
    }

    private void grade(ExamAttempt attempt, UUID actorId, String reason, Instant now) {
        Exam exam = exams.findById(attempt.examId()).orElseThrow();
        SnapshotContent snapshot = snapshots.snapshot(attempt.id())
                .orElseThrow(() -> new IllegalStateException("Attempt " + attempt.id() + " has no snapshot"));
        Map<String, AnswerPayload> given = new HashMap<>();
        answers.answers(attempt.id()).forEach(a -> given.put(a.itemKey(), json.readValue(a.payload(), AnswerPayload.class)));

        List<GradingFacade.GradeRequest> requests = new ArrayList<>();
        for (SnapshotContent.Section section : snapshot.sections()) {
            for (SnapshotContent.Item item : section.items()) {
                requests.add(new GradingFacade.GradeRequest(item.itemKey(), item.paperItemId(), item.questionVersionId(),
                        toAnswer(item, given.get(item.itemKey())), item.rule()));
            }
        }
        BigDecimal total = BigDecimal.ZERO;
        for (GradingFacade.ItemScore score : grading.grade(exam.id(), requests)) {
            scores.upsertItemScore(attempt.id(), new ScoreDao.ItemScoreRow(score.itemKey(), "SCORED", score.awarded(),
                    score.max(), score.explanation(), score.overrideId()), now);
            total = total.add(score.awarded());
        }
        if (exam.floorTotalAtZero() && total.signum() < 0) {
            total = BigDecimal.ZERO; // GRD-3: examiner's choice; negative totals are shown as-is otherwise
        }
        BigDecimal previous = attempt.completeGrading(total, actorId, INITIAL.equals(reason) ? null : reason, now);
        attempts.saveAndFlush(attempt);
        scores.insertHistory(ids.next(), attempt.id(), previous, attempt.totalScore(), reason, actorId, now);
        events.publishPending(attempt);
        events.auditSystem(INITIAL.equals(reason) ? "ATTEMPT_GRADED" : "ATTEMPT_REGRADED", attempt, reason,
                Map.of("total", attempt.totalScore().toPlainString(),
                        "previous", previous == null ? "" : previous.toPlainString()));
    }

    /** Maps the delivered (opaque) answer to the stable-ID answer that assessment grades; null when unanswered. */
    static Answer toAnswer(SnapshotContent.Item item, AnswerPayload payload) {
        if (payload == null) {
            return null;
        }
        return switch (payload) {
            case AnswerPayload.Choice choice -> {
                Set<String> stable = choice.optionIds().stream().map(item.opaqueToStable()::get)
                        .filter(Objects::nonNull).collect(Collectors.toSet());
                yield stable.isEmpty() ? null : new Answer.McqAnswer(stable);
            }
            case AnswerPayload.TrueFalse tf -> tf.value() == null ? null : new Answer.TrueFalseAnswer(tf.value());
            case AnswerPayload.FillBlank fib -> new Answer.FibAnswer(fib.blanks());
        };
    }
}
