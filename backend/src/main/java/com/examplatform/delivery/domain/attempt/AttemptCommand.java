package com.examplatform.delivery.domain.attempt;

/** Commands that move an attempt between states (PRD §7.1, ARCHITECTURE §3.4). */
public enum AttemptCommand {
    PASS_CHECK,
    START,
    PAUSE,
    RESUME,
    SUBMIT,
    AUTO_SUBMIT,
    TERMINATE,
    BEGIN_GRADING,
    COMPLETE_GRADING,
    REGRADE
}
