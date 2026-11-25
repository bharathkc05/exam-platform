package com.examplatform.delivery.api;

import java.util.Optional;
import java.util.UUID;

/** Read access to attempts for other modules (ARCHITECTURE §2.5). IDs and DTOs only. */
public interface AttemptQueryFacade {

    /** Ownership, state, exam and capabilities of an attempt; empty if it does not exist. */
    Optional<AttemptContext> context(UUID attemptId);
}
