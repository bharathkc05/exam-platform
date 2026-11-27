package com.examplatform.shared.events.proctoring;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A review case changed (PRD REV-1, REV-4, REV-5; AD-10). Published on {@code proctoring.review.lifecycle}, keyed by
 * attemptId. Delivery keeps {@code review_hold} and {@code invalidated} in step (RES-1, GRD-7) without depending on
 * proctoring.
 *
 * @param band    LOW, MEDIUM or HIGH
 * @param outcome CLEARED, WARNING_RECORDED or INVALIDATED for RESOLVED, otherwise {@code null}
 */
public record ReviewCaseEvent(UUID caseId, UUID attemptId, UUID examId, Kind kind, String band, String outcome,
                              Instant at) {

    public static final String TYPE = "ReviewCaseEvent";

    public enum Kind {
        OPENED,
        BAND_CHANGED,
        RESOLVED,
        REOPENED
    }

    public ReviewCaseEvent {
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(examId, "examId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(at, "at");
    }
}
