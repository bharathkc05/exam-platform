package com.examplatform.delivery.domain.attempt;

/** A guard of an attempt command failed (PRD ATT-1, ATT-3, ACC-4); the reason maps to a stable error code. */
public class AttemptRuleViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        /** PRD ATT-1: start only within [entryOpensAt, entryClosesAt]. */
        OUTSIDE_ENTRY_WINDOW,
        /** PRD §5.6: the system check expired (checkValidUntil) and must be re-run. */
        CHECK_EXPIRED,
        /** PRD ATT-3: no further section, or the requested section is not the current one. */
        SECTION_LOCKED,
        /** PRD ATT-5: auto-submit only once the deadline has passed. */
        DEADLINE_NOT_REACHED,
        /** PRD §7.1: reason is mandatory for pause/extend/terminate. */
        REASON_REQUIRED,
        /** PRD ACC-4: only extra-time increases after the start; ATT-2 extensions must be positive. */
        INVALID_TIME_CHANGE
    }

    private final Reason reason;

    public AttemptRuleViolation(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
