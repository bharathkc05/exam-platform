package com.examplatform.shared.attempts;

import java.util.List;
import java.util.UUID;

/**
 * Which attempts of a user are running right now (IN_PROGRESS or PAUSED_BY_PROCTOR). Implemented by delivery and
 * consumed by identity for PRD AUTH-7: a candidate deactivated mid-attempt keeps the session until the attempt
 * ends. Living in {@code shared} keeps identity independent of delivery (delivery already depends on identity).
 */
public interface RunningAttempts {

    record RunningAttempt(UUID attemptId, UUID examId) {
    }

    List<RunningAttempt> forUser(UUID userId);
}
