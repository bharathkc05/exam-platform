package com.examplatform.delivery.domain.attempt;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Exam timing and the candidate's accommodation, copied onto the attempt at start (PRD ATT-1, ATT-2, ACC-2).
 *
 * @param firstSection the first section's configured duration, or {@code null} if it is untimed
 * @param sessionId    the browser session that acquired the single-session lock (PRD AUTH-6)
 */
public record StartContext(Instant entryOpensAt, Instant entryClosesAt, Instant hardCloseAt, Duration duration,
                           Duration extra, boolean accessibilityMode, Duration firstSection, String sessionId) {

    public StartContext {
        Objects.requireNonNull(entryOpensAt, "entryOpensAt");
        Objects.requireNonNull(entryClosesAt, "entryClosesAt");
        Objects.requireNonNull(hardCloseAt, "hardCloseAt");
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(extra, "extra");
        Objects.requireNonNull(sessionId, "sessionId");
    }
}
