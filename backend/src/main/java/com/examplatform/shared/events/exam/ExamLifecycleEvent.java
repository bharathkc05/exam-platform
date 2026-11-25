package com.examplatform.shared.events.exam;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An exam changed lifecycle state (PRD §7.2, AD-10). Published on {@code exam.lifecycle}, keyed by examId.
 * Consumers: execution (similarity on CLOSED, P3), proctoring (retention on RESULTS_RELEASED, P2) and the
 * candidate notifier (CANCELLED, PRD EXM-5).
 */
public record ExamLifecycleEvent(UUID examId, Kind kind, Instant at) {

    public static final String TYPE = "ExamLifecycleEvent";

    public enum Kind {
        OPENED,
        CLOSED,
        RESULTS_RELEASED,
        CANCELLED,
        ARCHIVED
    }

    public ExamLifecycleEvent {
        Objects.requireNonNull(examId, "examId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(at, "at");
    }
}
