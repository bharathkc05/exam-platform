package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.attempt.AttemptRuleViolation;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.IllegalTransitionException;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs an attempt command in its own transaction and maps its failures (PRD §7.1, ARCHITECTURE §3.4): a lost
 * optimistic-lock race or an illegal transition becomes 409 with the attempt's current state (the latter is also
 * audited), and guard failures get their stable codes. Mapping happens outside the transaction, so the current
 * state is read fresh after the rollback.
 */
@Component
class AttemptCommands {

    private final TransactionTemplate tx;
    private final AttemptRepository attempts;
    private final AttemptEvents events;

    AttemptCommands(TransactionTemplate tx, AttemptRepository attempts, AttemptEvents events) {
        this.tx = tx;
        this.attempts = attempts;
        this.events = events;
    }

    <T> T run(CurrentUser actor, UUID attemptId, String command, RequestOrigin origin, Supplier<T> body) {
        try {
            return tx.execute(status -> body.get());
        } catch (OptimisticLockingFailureException e) {
            throw ApiException.conflict(ErrorCodes.CONCURRENT_MODIFICATION,
                    "The attempt changed concurrently; refresh and retry", currentState(attemptId));
        } catch (IllegalTransitionException e) {
            UUID examId = tx.execute(s -> attempts.findById(attemptId).map(ExamAttempt::examId).orElse(null));
            events.auditRejected(actor, attemptId, examId, e.from(), command, origin);
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(), e.from().name());
        } catch (AttemptRuleViolation e) {
            throw toApi(e, currentState(attemptId));
        }
    }

    /** Owner-only access: other users get 404 so attempt IDs cannot be probed. */
    ExamAttempt owned(UUID attemptId, CurrentUser user) {
        return attempts.findById(attemptId)
                .filter(a -> a.userId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
    }

    String currentState(UUID attemptId) {
        return tx.execute(s -> attempts.findById(attemptId).map(a -> a.state().name()).orElse(null));
    }

    static ApiException toApi(AttemptRuleViolation e, String currentState) {
        return switch (e.reason()) {
            case OUTSIDE_ENTRY_WINDOW -> ApiException.conflict(ErrorCodes.OUTSIDE_ENTRY_WINDOW, e.getMessage(), currentState);
            case CHECK_EXPIRED -> ApiException.conflict(ErrorCodes.CHECK_EXPIRED, e.getMessage(), currentState);
            case SECTION_LOCKED -> ApiException.conflict(ErrorCodes.SECTION_LOCKED, e.getMessage(), currentState);
            case DEADLINE_NOT_REACHED -> ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(),
                    currentState);
            case REASON_REQUIRED, INVALID_TIME_CHANGE ->
                    new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, e.getMessage());
        };
    }
}
