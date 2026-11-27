package com.examplatform.proctoring.domain;

import com.examplatform.shared.events.proctoring.ReviewCaseEvent;
import com.examplatform.shared.events.proctoring.ReviewCaseEvent.Kind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A human review of one attempt (PRD REV-1, REV-4, REV-5, §7.3): OPEN → IN_REVIEW (claimed) → RESOLVED;
 * IN_REVIEW → OPEN (release or 30-minute timeout); RESOLVED → IN_REVIEW (ADMIN reopen with reason). Outcomes never
 * change marks or attempt state by themselves (FLG-4); delivery only withholds or marks invalidated results.
 */
@Entity
@Table(schema = "proctoring", name = "review_cases")
public class ReviewCase {

    public enum Status {
        OPEN,
        IN_REVIEW,
        RESOLVED
    }

    public enum Outcome {
        CLEARED,
        WARNING_RECORDED,
        INVALIDATED
    }

    /** REV-4: a claimed case without activity for this long goes back to the queue. */
    public static final Duration CLAIM_TIMEOUT = Duration.ofMinutes(30);

    @Id
    private UUID id;

    @Column(name = "attempt_id", nullable = false, updatable = false)
    private UUID attemptId;

    @Column(name = "exam_id", nullable = false, updatable = false)
    private UUID examId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Band band;

    @Column(name = "flag_count", nullable = false)
    private int flagCount;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "claimed_by")
    private UUID claimedBy;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "last_activity_at")
    private Instant lastActivityAt;

    @Column(nullable = false)
    private boolean escalated;

    @Enumerated(EnumType.STRING)
    private Outcome outcome;

    @Column(name = "outcome_note")
    private String outcomeNote;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    @Transient
    private final List<ReviewCaseEvent> pendingEvents = new ArrayList<>();

    protected ReviewCase() {
    }

    /** REV-1: auto-created at MEDIUM or above, on a CRITICAL flag, on termination, or opened by an examiner. */
    public static ReviewCase open(UUID id, UUID attemptId, UUID examId, Band band, int flagCount, Instant submittedAt,
                                  Instant now) {
        ReviewCase c = new ReviewCase();
        c.id = Objects.requireNonNull(id, "id");
        c.attemptId = Objects.requireNonNull(attemptId, "attemptId");
        c.examId = Objects.requireNonNull(examId, "examId");
        c.status = Status.OPEN;
        c.band = band;
        c.flagCount = flagCount;
        c.submittedAt = submittedAt;
        c.createdAt = now;
        c.lastActivityAt = now;
        c.record(Kind.OPENED, now);
        return c;
    }

    /** Keeps band and flag count current; returns whether the band changed (published as BAND_CHANGED). */
    public boolean refresh(Band newBand, int newFlagCount, Instant now) {
        flagCount = newFlagCount;
        if (newBand == band) {
            return false;
        }
        band = newBand;
        record(Kind.BAND_CHANGED, now);
        return true;
    }

    public void attemptEnded(Instant at) {
        if (submittedAt == null) {
            submittedAt = at;
        }
    }

    /** REV-4: OPEN → IN_REVIEW by a reviewer; re-claiming one's own case refreshes the activity. */
    public void claim(UUID reviewer, Instant now) {
        if (status == Status.IN_REVIEW && reviewer.equals(claimedBy)) {
            lastActivityAt = now;
            return;
        }
        require(status == Status.OPEN, "only OPEN cases can be claimed");
        status = Status.IN_REVIEW;
        claimedBy = reviewer;
        claimedAt = now;
        lastActivityAt = now;
    }

    /** IN_REVIEW → OPEN, by the claimant (or ADMIN, decided by the caller). */
    public void release(Instant now) {
        require(status == Status.IN_REVIEW, "only claimed cases can be released");
        status = Status.OPEN;
        claimedBy = null;
        claimedAt = null;
        lastActivityAt = now;
    }

    /** REV-4: auto-release after {@link #CLAIM_TIMEOUT} without activity. */
    public boolean releaseIfStale(Instant now) {
        if (status == Status.IN_REVIEW && lastActivityAt != null && !now.isBefore(lastActivityAt.plus(CLAIM_TIMEOUT))) {
            release(now);
            return true;
        }
        return false;
    }

    public void touch(UUID actor, Instant now) {
        if (status == Status.IN_REVIEW && actor.equals(claimedBy)) {
            lastActivityAt = now;
        }
    }

    /**
     * REV-5: the claimant records an outcome with a mandatory note. INVALIDATED needs EXAMINER or ADMIN; a PROCTOR
     * recommending it escalates the case to the exam owner instead ({@link #escalate}).
     */
    public void resolve(Outcome result, String note, UUID actor, boolean mayInvalidate, Instant now) {
        require(status == Status.IN_REVIEW, "claim the case before resolving it");
        require(actor.equals(claimedBy), "only the reviewer who claimed the case can resolve it");
        require(note != null && !note.isBlank(), "a note is required");
        require(result != Outcome.INVALIDATED || mayInvalidate, "only an examiner or admin can invalidate an attempt");
        status = Status.RESOLVED;
        outcome = result;
        outcomeNote = note.strip();
        resolvedBy = actor;
        resolvedAt = now;
        lastActivityAt = now;
        record(Kind.RESOLVED, now);
    }

    /** REV-5: a proctor recommends invalidation; the case returns to the queue marked for the exam owner. */
    public void escalate(UUID actor, Instant now) {
        require(status == Status.IN_REVIEW && actor.equals(claimedBy), "claim the case before escalating it");
        escalated = true;
        release(now);
    }

    /** REV-5, §7.3: ADMIN reopens a resolved case with a reason; it is claimed by that admin. */
    public void reopen(UUID admin, Instant now) {
        require(status == Status.RESOLVED, "only resolved cases can be reopened");
        status = Status.IN_REVIEW;
        outcome = null;
        outcomeNote = null;
        resolvedBy = null;
        resolvedAt = null;
        claimedBy = admin;
        claimedAt = now;
        lastActivityAt = now;
        record(Kind.REOPENED, now);
    }

    public List<ReviewCaseEvent> drainEvents() {
        List<ReviewCaseEvent> drained = List.copyOf(pendingEvents);
        pendingEvents.clear();
        return drained;
    }

    private void record(Kind kind, Instant now) {
        pendingEvents.add(new ReviewCaseEvent(id, attemptId, examId, kind, band.name(),
                outcome == null ? null : outcome.name(), now));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new ReviewRuleViolation(message);
        }
    }

    public UUID id() {
        return id;
    }

    public UUID attemptId() {
        return attemptId;
    }

    public UUID examId() {
        return examId;
    }

    public Status status() {
        return status;
    }

    public Band band() {
        return band;
    }

    public int flagCount() {
        return flagCount;
    }

    public Instant submittedAt() {
        return submittedAt;
    }

    public UUID claimedBy() {
        return claimedBy;
    }

    public Instant lastActivityAt() {
        return lastActivityAt;
    }

    public boolean escalated() {
        return escalated;
    }

    public Outcome outcome() {
        return outcome;
    }

    public String outcomeNote() {
        return outcomeNote;
    }

    public UUID resolvedBy() {
        return resolvedBy;
    }

    public Instant resolvedAt() {
        return resolvedAt;
    }

    public Instant createdAt() {
        return createdAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ReviewCase other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return ReviewCase.class.hashCode();
    }
}
