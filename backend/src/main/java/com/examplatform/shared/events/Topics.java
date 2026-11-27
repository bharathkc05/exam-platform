package com.examplatform.shared.events;

/**
 * Kafka topic names (ARCHITECTURE §5.4). Never hard-code a topic string elsewhere. Topics of later phases
 * are added together with the phase that produces them.
 */
public final class Topics {

    /** Exam OPENED / CLOSED / RESULTS_RELEASED / CANCELLED / ARCHIVED. Key: examId. */
    public static final String EXAM_LIFECYCLE = "exam.lifecycle";

    /** Attempt state transitions; per-attempt order guaranteed. Key: attemptId. */
    public static final String ATTEMPT_LIFECYCLE = "exam.attempt.lifecycle";

    /** Debounced risk flags, client- and server-sourced. Key: attemptId. */
    public static final String TELEMETRY_FLAGGED = "proctoring.telemetry.flagged";

    /** Review case OPENED / BAND_CHANGED / RESOLVED / REOPENED. Key: attemptId. */
    public static final String REVIEW_LIFECYCLE = "proctoring.review.lifecycle";

    /** Audit entries; single partition for the global hash chain (AD-11). Key: aggregateId. */
    public static final String AUDIT_TRAIL = "audit.trail.immutable";

    /** DPDP export/erasure requests between identity and proctoring (PRD PRV-3, AD-23). Key: userId. */
    public static final String PRIVACY_ERASURE = "identity.privacy.erasure";

    private Topics() {
    }
}
