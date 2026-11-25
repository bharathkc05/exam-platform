package com.examplatform.delivery.api;

import java.util.Set;
import java.util.UUID;

/**
 * What other modules may know about an attempt (ARCHITECTURE §2.5).
 *
 * @param state        the attempt state name (PRD §7.1)
 * @param capabilities the exam's proctoring capability names (PRD EXM-2)
 */
public record AttemptContext(UUID attemptId, UUID examId, UUID userId, String state, Set<String> capabilities) {

    public AttemptContext {
        capabilities = Set.copyOf(capabilities);
    }

    /** IN_PROGRESS or PAUSED_BY_PROCTOR. */
    public boolean running() {
        return "IN_PROGRESS".equals(state) || "PAUSED_BY_PROCTOR".equals(state);
    }
}
