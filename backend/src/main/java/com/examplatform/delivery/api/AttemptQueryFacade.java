package com.examplatform.delivery.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read access to attempts for other modules (ARCHITECTURE §2.5). IDs and DTOs only. */
public interface AttemptQueryFacade {

    /** Ownership, state, exam and capabilities of an attempt; empty if it does not exist. */
    Optional<AttemptContext> context(UUID attemptId);

    /**
     * Every attempt of a user with what the candidate may know about its result (PRD PRV-3 export and erasure
     * deferral). Scores only for RELEASED results; never answers.
     */
    List<UserAttempt> attemptsOf(UUID userId);

    /**
     * @param result  NOT_RELEASED, UNDER_REVIEW, INVALIDATED or RELEASED (candidate view, PRD RES-1)
     * @param settled no result is pending for this attempt: never started, or released and graded or invalidated
     */
    record UserAttempt(UUID attemptId, UUID examId, String examTitle, String state, Instant startedAt,
                       Instant submittedAt, String result, BigDecimal total, BigDecimal max, boolean settled) {
    }
}
