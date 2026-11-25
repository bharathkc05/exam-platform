package com.examplatform.delivery.domain.attempt;

/** Attempt states (PRD §7.1, ARCHITECTURE §3.4). */
public enum AttemptState {
    NOT_STARTED,
    READY,
    IN_PROGRESS,
    PAUSED_BY_PROCTOR,
    SUBMITTED,
    AUTO_SUBMITTED,
    TERMINATED,
    GRADING,
    GRADED;

    /** PRD §7.1: no answers are accepted once the attempt reaches one of these. */
    public boolean isCandidateTerminal() {
        return switch (this) {
            case SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED -> true;
            case NOT_STARTED, READY, IN_PROGRESS, PAUSED_BY_PROCTOR -> false;
        };
    }

    /** States in which the attempt is running and holds the single-session lock (PRD AUTH-6). */
    public boolean isLive() {
        return this == IN_PROGRESS || this == PAUSED_BY_PROCTOR;
    }
}
