package com.examplatform.delivery.domain.attempt;

import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent.Kind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

/**
 * Attempt aggregate (PRD §7.1, ATT-*, ARCHITECTURE §3.4). Every state change goes through a method here and the
 * transition table, and is saved with {@code @Version} (invariant 4); a concurrent loser gets a 409. Lifecycle
 * events are collected and drained into the outbox by the application service in the same transaction.
 *
 * <p>The deadline is computed by {@link DeadlinePolicy#deadline} at start. Pause, resume, extensions and
 * accommodation increases then shift it by exact increments, which keeps it equal to the PRD ATT-2 formula without
 * reloading exam timing.
 *
 * <p>{@code @DynamicUpdate}: the degraded session lock (PRD F8) updates {@code active_session_id} and
 * {@code session_seen_at} with SQL; a full-row update from a stale entity must not overwrite them.
 */
@Entity
@Table(schema = "delivery", name = "exam_attempts")
@DynamicUpdate
public class ExamAttempt {

    @Id
    private UUID id;

    @Column(name = "exam_id", nullable = false, updatable = false)
    private UUID examId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AttemptState state;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "deadline_at")
    private Instant deadlineAt;

    @Column(name = "paused_at")
    private Instant pausedAt;

    @Column(name = "total_paused_seconds", nullable = false)
    private int totalPausedSeconds;

    @Column(name = "granted_seconds", nullable = false)
    private int grantedSeconds;

    @Column(name = "extra_seconds", nullable = false)
    private int extraSeconds;

    @Column(name = "accessibility_mode", nullable = false)
    private boolean accessibilityMode;

    @Column(name = "current_section", nullable = false)
    private short currentSection;

    @Column(name = "section_deadline_at")
    private Instant sectionDeadlineAt;

    @Column(name = "check_valid_until")
    private Instant checkValidUntil;

    @Column(name = "active_session_id")
    private String activeSessionId;

    @Column(name = "session_seen_at")
    private Instant sessionSeenAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "receipt_id")
    private String receiptId;

    @Column(name = "terminated_reason")
    private String terminatedReason;

    @Column(name = "total_score")
    private BigDecimal totalScore;

    @Column(name = "review_hold", nullable = false)
    private boolean reviewHold;

    @Column(name = "invalidated", nullable = false)
    private boolean invalidated;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    @Transient
    private final List<AttemptLifecycleEvent> pendingEvents = new ArrayList<>();

    protected ExamAttempt() {
    }

    /** For tests and fixtures; production attempts are created NOT_STARTED at publish (PRD EXM-4). */
    public static ExamAttempt notStarted(UUID id, UUID examId, UUID userId, Instant now) {
        ExamAttempt attempt = new ExamAttempt();
        attempt.id = Objects.requireNonNull(id, "id");
        attempt.examId = Objects.requireNonNull(examId, "examId");
        attempt.userId = Objects.requireNonNull(userId, "userId");
        attempt.state = AttemptState.NOT_STARTED;
        attempt.currentSection = 1;
        attempt.createdAt = now;
        return attempt;
    }

    // ---- candidate commands ------------------------------------------------------------------------------

    /** PRD §5.6: NOT_STARTED/READY → READY; a re-check refreshes the validity. */
    public void markReady(Instant validUntil) {
        state = AttemptTransitions.next(state, AttemptCommand.PASS_CHECK);
        checkValidUntil = Objects.requireNonNull(validUntil, "validUntil");
    }

    /**
     * PRD ATT-1/ATT-2/ATT-3: READY → IN_PROGRESS within the entry window and a valid check. Access code, lock,
     * snapshot and consent guards are checked by the caller, which owns those resources.
     */
    public void start(StartContext ctx, Instant now) {
        AttemptState next = AttemptTransitions.next(state, AttemptCommand.START);
        if (now.isBefore(ctx.entryOpensAt()) || now.isAfter(ctx.entryClosesAt())) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.OUTSIDE_ENTRY_WINDOW,
                    "The exam can be started between entryOpensAt and entryClosesAt");
        }
        if (checkValidUntil == null || now.isAfter(checkValidUntil)) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.CHECK_EXPIRED,
                    "The system check has expired; run it again");
        }
        state = next;
        startedAt = now;
        extraSeconds = Math.toIntExact(ctx.extra().toSeconds());
        accessibilityMode = ctx.accessibilityMode();
        deadlineAt = DeadlinePolicy.deadline(now, ctx.duration(), ctx.extra(), ctx.hardCloseAt(), Duration.ZERO,
                Duration.ZERO);
        currentSection = 1;
        sectionDeadlineAt = ctx.firstSection() == null ? null
                : DeadlinePolicy.sectionDeadline(now, ctx.firstSection(), ctx.duration(), ctx.extra(), deadlineAt);
        activeSessionId = ctx.sessionId();
        sessionSeenAt = now;
        record(Kind.STARTED, now, null, null);
    }

    /**
     * PRD AUTH-6: binds the running attempt to {@code sessionId} after the lock was (re)acquired.
     *
     * @return {@code true} if a different session held it before, i.e. a takeover (DEVICE_CHANGE)
     */
    public boolean bindSession(String sessionId, Instant now) {
        requireLive("bind a session");
        boolean takeover = activeSessionId != null && !activeSessionId.equals(sessionId);
        activeSessionId = sessionId;
        sessionSeenAt = now;
        return takeover;
    }

    /**
     * PRD ATT-3: locks the current section and opens the next one (candidate "leave" or section expiry).
     *
     * @param nextSection the next section's configured duration, or {@code null} if untimed
     * @param duration    the exam duration, for the accommodation factor (PRD ACC-2)
     */
    public void advanceSection(int sectionCount, Duration nextSection, Duration duration, Instant now) {
        requireState(AttemptState.IN_PROGRESS, "change section");
        if (currentSection >= sectionCount) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.SECTION_LOCKED, "This is the last section");
        }
        currentSection++;
        sectionDeadlineAt = nextSection == null ? null
                : DeadlinePolicy.sectionDeadline(now, nextSection, duration, extra(), deadlineAt);
    }

    /** PRD ATT-8: IN_PROGRESS → SUBMITTED with a receipt. */
    public void submit(String receipt, Instant now) {
        state = AttemptTransitions.next(state, AttemptCommand.SUBMIT);
        end(receipt, now);
        record(Kind.SUBMITTED, now, null, null);
    }

    // ---- system commands ---------------------------------------------------------------------------------

    /** PRD ATT-5: IN_PROGRESS → AUTO_SUBMITTED once the deadline has passed. */
    public void autoSubmit(String receipt, Instant now) {
        AttemptState next = AttemptTransitions.next(state, AttemptCommand.AUTO_SUBMIT);
        if (now.isBefore(deadlineAt)) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.DEADLINE_NOT_REACHED,
                    "The deadline has not passed");
        }
        state = next;
        end(receipt, now);
        record(Kind.AUTO_SUBMITTED, now, null, "DEADLINE");
    }

    /**
     * PRD ATT-3: the final section's timer ran out before the attempt deadline. Nothing is left to answer, so the
     * attempt is auto-submitted (IN_PROGRESS → AUTO_SUBMITTED).
     */
    public void finishFinalSection(int sectionCount, String receipt, Instant now) {
        AttemptState next = AttemptTransitions.next(state, AttemptCommand.AUTO_SUBMIT);
        if (currentSection < sectionCount || sectionDeadlineAt == null || now.isBefore(sectionDeadlineAt)) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.DEADLINE_NOT_REACHED,
                    "The final section's time has not run out");
        }
        state = next;
        end(receipt, now);
        record(Kind.AUTO_SUBMITTED, now, null, "FINAL_SECTION_TIME_UP");
    }

    // ---- proctor / admin commands ------------------------------------------------------------------------

    /** PRD §7.1: IN_PROGRESS → PAUSED_BY_PROCTOR; the timer freezes until resume. */
    public void pause(UUID actorId, String reason, Instant now) {
        requireReason(reason);
        state = AttemptTransitions.next(state, AttemptCommand.PAUSE);
        pausedAt = now;
        record(Kind.PAUSED, now, actorId, reason);
    }

    /**
     * PRD §7.1, LIV-4: PAUSED_BY_PROCTOR → IN_PROGRESS. The paused time is added to the deadline and to the running
     * section's deadline (ATT-2).
     *
     * @return the paused duration
     */
    public Duration resume(UUID actorId, String reason, Instant now) {
        state = AttemptTransitions.next(state, AttemptCommand.RESUME);
        Duration paused = Duration.between(pausedAt, now);
        if (paused.isNegative()) {
            paused = Duration.ZERO;
        }
        paused = Duration.ofSeconds(paused.toSeconds());
        pausedAt = null;
        totalPausedSeconds += Math.toIntExact(paused.toSeconds());
        deadlineAt = deadlineAt.plus(paused);
        if (sectionDeadlineAt != null) {
            sectionDeadlineAt = min(sectionDeadlineAt.plus(paused), deadlineAt);
        }
        record(Kind.RESUMED, now, actorId, reason);
        return paused;
    }

    /** PRD ATT-2/ATT-6: granted (compensatory) time, audited with a reason; while running or paused. */
    public void extend(Duration granted, UUID actorId, String reason, Instant now) {
        requireReason(reason);
        requireLive("extend");
        if (granted.isNegative() || granted.isZero()) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.INVALID_TIME_CHANGE,
                    "Granted time must be positive");
        }
        shiftDeadline(granted);
        grantedSeconds += Math.toIntExact(granted.toSeconds());
        record(Kind.EXTENDED, now, actorId, reason);
    }

    /**
     * PRD ACC-4: after the start only extra-time increases apply; the deadline and the running section scale by
     * the new factor (ACC-2).
     *
     * @param currentSectionDuration the running section's configured duration, or {@code null} if untimed
     * @return whether the attempt's timing changed
     */
    public boolean applyExtraTime(Duration newExtra, Duration currentSectionDuration, Duration duration,
                                  UUID actorId, Instant now) {
        Duration oldExtra = extra();
        if (newExtra.compareTo(oldExtra) < 0) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.INVALID_TIME_CHANGE,
                    "Extra time can only be increased once the attempt has started");
        }
        if (newExtra.equals(oldExtra) || !state.isLive()) {
            return false;
        }
        Instant oldDeadline = deadlineAt;
        deadlineAt = deadlineAt.plus(newExtra.minus(oldExtra));
        extraSeconds = Math.toIntExact(newExtra.toSeconds());
        if (sectionDeadlineAt != null) {
            Instant shifted = sectionDeadlineAt.equals(oldDeadline) ? deadlineAt
                    : sectionDeadlineAt.plus(currentSectionDuration == null ? Duration.ZERO
                            : DeadlinePolicy.scaledSection(currentSectionDuration, duration, newExtra)
                                    .minus(DeadlinePolicy.scaledSection(currentSectionDuration, duration, oldExtra)));
            sectionDeadlineAt = min(shifted, deadlineAt);
        }
        record(Kind.EXTENDED, now, actorId, "ACCOMMODATION");
        return true;
    }

    /** PRD §7.1: IN_PROGRESS/PAUSED_BY_PROCTOR → TERMINATED with a mandatory reason. */
    public void terminate(UUID actorId, String reason, String receipt, Instant now) {
        requireReason(reason);
        state = AttemptTransitions.next(state, AttemptCommand.TERMINATE);
        pausedAt = null;
        terminatedReason = reason;
        end(receipt, now);
        record(Kind.TERMINATED, now, actorId, reason);
    }

    // ---- grading (PRD GRD-1, GRD-4, GRD-6) ---------------------------------------------------------------

    /** SUBMITTED / AUTO_SUBMITTED / TERMINATED → GRADING. */
    public void beginGrading(Instant now) {
        state = AttemptTransitions.next(state, AttemptCommand.BEGIN_GRADING);
        record(Kind.GRADING_STARTED, now, null, null);
    }

    /**
     * GRADING → GRADED once every item is evaluated (GRD-4).
     *
     * @param reason {@code null} for the first grading, otherwise why the total changed (e.g. a regrade)
     * @return the previous total, {@code null} on first grading
     */
    public BigDecimal completeGrading(BigDecimal total, UUID actorId, String reason, Instant now) {
        state = AttemptTransitions.next(state, AttemptCommand.COMPLETE_GRADING);
        BigDecimal previous = totalScore;
        totalScore = total.setScale(2, RoundingMode.HALF_UP);
        record(Kind.GRADED, now, actorId, reason);
        return previous;
    }

    /** GRD-6: GRADED → GRADING for a regrade; the old total stays until the new one is computed. */
    public void reopenForRegrade(UUID actorId, String reason, Instant now) {
        state = AttemptTransitions.next(state, AttemptCommand.REGRADE);
        record(Kind.GRADING_STARTED, now, actorId, reason);
    }

    // ---- review outcomes (PRD RES-1, GRD-7) ---------------------------------------------------------------

    /** RES-1: a result is withheld while its review case is unresolved. Never touches state or score (FLG-4). */
    public void holdForReview(boolean held) {
        this.reviewHold = held;
    }

    /** GRD-7: the review outcome INVALIDATED; the computed score is kept internally but not shown. */
    public void invalidate() {
        this.invalidated = true;
    }

    /** An ADMIN reopening a case lifts a previous invalidation until the new outcome. */
    public void clearInvalidation() {
        this.invalidated = false;
    }

    public List<AttemptLifecycleEvent> drainEvents() {
        List<AttemptLifecycleEvent> drained = List.copyOf(pendingEvents);
        pendingEvents.clear();
        return drained;
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private void shiftDeadline(Duration by) {
        Instant oldDeadline = deadlineAt;
        deadlineAt = deadlineAt.plus(by);
        if (sectionDeadlineAt != null && sectionDeadlineAt.equals(oldDeadline)) {
            sectionDeadlineAt = deadlineAt; // the section was capped by the attempt deadline (ATT-3)
        }
    }

    private void end(String receipt, Instant now) {
        submittedAt = now;
        receiptId = Objects.requireNonNull(receipt, "receipt");
        sectionDeadlineAt = null;
    }

    private void record(Kind kind, Instant now, UUID actorId, String reason) {
        pendingEvents.add(new AttemptLifecycleEvent(id, examId, userId, kind, now,
                state.isCandidateTerminal() ? null : deadlineAt, actorId, reason));
    }

    private void requireState(AttemptState required, String action) {
        if (state != required) {
            throw new IllegalTransitionException(state, action);
        }
    }

    private void requireLive(String action) {
        if (!state.isLive()) {
            throw new IllegalTransitionException(state, action);
        }
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new AttemptRuleViolation(AttemptRuleViolation.Reason.REASON_REQUIRED, "A reason is required");
        }
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    // ---- accessors ---------------------------------------------------------------------------------------

    public UUID id() {
        return id;
    }

    public UUID examId() {
        return examId;
    }

    public UUID userId() {
        return userId;
    }

    public AttemptState state() {
        return state;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant deadlineAt() {
        return deadlineAt;
    }

    public Instant pausedAt() {
        return pausedAt;
    }

    public Duration totalPaused() {
        return Duration.ofSeconds(totalPausedSeconds);
    }

    public Duration granted() {
        return Duration.ofSeconds(grantedSeconds);
    }

    public Duration extra() {
        return Duration.ofSeconds(extraSeconds);
    }

    public boolean accessibilityMode() {
        return accessibilityMode;
    }

    public int currentSection() {
        return currentSection;
    }

    public Instant sectionDeadlineAt() {
        return sectionDeadlineAt;
    }

    public Instant checkValidUntil() {
        return checkValidUntil;
    }

    public String activeSessionId() {
        return activeSessionId;
    }

    public Instant submittedAt() {
        return submittedAt;
    }

    public String receiptId() {
        return receiptId;
    }

    public String terminatedReason() {
        return terminatedReason;
    }

    public BigDecimal totalScore() {
        return totalScore;
    }

    /** RES-1: withheld while a review case is unresolved (maintained from M8). */
    public boolean reviewHold() {
        return reviewHold;
    }

    /** GRD-7: a review outcome invalidated the attempt (maintained from M8). */
    public boolean invalidated() {
        return invalidated;
    }

    public Long version() {
        return version;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ExamAttempt other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return ExamAttempt.class.hashCode();
    }
}
