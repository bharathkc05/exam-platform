package com.examplatform.shared.events.attempt;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An attempt changed state or timing (PRD §7.1, ATT-2). Published on {@code exam.attempt.lifecycle}, keyed by
 * attemptId, so each attempt's events arrive in order. Consumers: grading (M7), the candidate notifier, live
 * tiles (P4) and final code evaluation (P3).
 *
 * <p>A flat record with a {@link Kind} rather than a sealed hierarchy: event contracts depend on {@code java.*}
 * only (ARCHITECTURE §2.4 rule 4), so they carry no Jackson subtype annotations.
 *
 * @param deadline the attempt deadline after the change, or {@code null} once the attempt has ended
 * @param reason   the actor's reason for proctor/admin actions, or a short system cause; never free text from
 *                 candidates
 */
public record AttemptLifecycleEvent(
        UUID attemptId,
        UUID examId,
        UUID userId,
        Kind kind,
        Instant at,
        Instant deadline,
        UUID actorId,
        String reason) {

    public static final String TYPE = "AttemptLifecycleEvent";

    public enum Kind {
        STARTED,
        PAUSED,
        RESUMED,
        /** The deadline moved: granted time (ATT-2) or an accommodation increase (ACC-4). */
        EXTENDED,
        SUBMITTED,
        AUTO_SUBMITTED,
        TERMINATED,
        GRADING_STARTED,
        GRADED;

        /** The attempt stopped accepting answers (PRD §7.1 candidate-terminal). */
        public boolean endsAttempt() {
            return this == SUBMITTED || this == AUTO_SUBMITTED || this == TERMINATED;
        }
    }

    public AttemptLifecycleEvent {
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(examId, "examId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(at, "at");
    }
}
