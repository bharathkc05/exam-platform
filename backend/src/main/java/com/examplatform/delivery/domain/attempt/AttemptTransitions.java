package com.examplatform.delivery.domain.attempt;

import static com.examplatform.delivery.domain.attempt.AttemptCommand.AUTO_SUBMIT;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.BEGIN_GRADING;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.COMPLETE_GRADING;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.PASS_CHECK;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.PAUSE;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.REGRADE;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.RESUME;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.START;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.SUBMIT;
import static com.examplatform.delivery.domain.attempt.AttemptCommand.TERMINATE;
import static com.examplatform.delivery.domain.attempt.AttemptState.AUTO_SUBMITTED;
import static com.examplatform.delivery.domain.attempt.AttemptState.GRADED;
import static com.examplatform.delivery.domain.attempt.AttemptState.GRADING;
import static com.examplatform.delivery.domain.attempt.AttemptState.IN_PROGRESS;
import static com.examplatform.delivery.domain.attempt.AttemptState.NOT_STARTED;
import static com.examplatform.delivery.domain.attempt.AttemptState.PAUSED_BY_PROCTOR;
import static com.examplatform.delivery.domain.attempt.AttemptState.READY;
import static com.examplatform.delivery.domain.attempt.AttemptState.SUBMITTED;
import static com.examplatform.delivery.domain.attempt.AttemptState.TERMINATED;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * The attempt state machine as a transition table (PRD §7.1, ARCHITECTURE §3.4). Anything not listed is illegal.
 * {@link ExamAttempt} is the only caller that changes state (invariant 4).
 */
final class AttemptTransitions {

    private static final Map<AttemptState, EnumMap<AttemptCommand, AttemptState>> TABLE =
            new EnumMap<>(AttemptState.class);

    static {
        on(NOT_STARTED, PASS_CHECK, READY);
        on(READY, PASS_CHECK, READY); // a re-check refreshes checkValidUntil
        on(READY, START, IN_PROGRESS);
        on(IN_PROGRESS, PAUSE, PAUSED_BY_PROCTOR);
        on(PAUSED_BY_PROCTOR, RESUME, IN_PROGRESS);
        on(IN_PROGRESS, SUBMIT, SUBMITTED);
        on(IN_PROGRESS, AUTO_SUBMIT, AUTO_SUBMITTED);
        on(IN_PROGRESS, TERMINATE, TERMINATED);
        on(PAUSED_BY_PROCTOR, TERMINATE, TERMINATED);
        on(SUBMITTED, BEGIN_GRADING, GRADING);
        on(AUTO_SUBMITTED, BEGIN_GRADING, GRADING);
        on(TERMINATED, BEGIN_GRADING, GRADING);
        on(GRADING, COMPLETE_GRADING, GRADED);
        on(GRADED, REGRADE, GRADING);
    }

    private AttemptTransitions() {
    }

    private static void on(AttemptState from, AttemptCommand command, AttemptState to) {
        TABLE.computeIfAbsent(from, k -> new EnumMap<>(AttemptCommand.class)).put(command, to);
    }

    /** @throws IllegalTransitionException if the table has no entry for (from, command) */
    static AttemptState next(AttemptState from, AttemptCommand command) {
        EnumMap<AttemptCommand, AttemptState> row = TABLE.get(from);
        AttemptState to = row == null ? null : row.get(command);
        if (to == null) {
            throw new IllegalTransitionException(from, command);
        }
        return to;
    }

    static Set<AttemptCommand> allowed(AttemptState from) {
        EnumMap<AttemptCommand, AttemptState> row = TABLE.get(from);
        return row == null ? Set.of() : Collections.unmodifiableSet(row.keySet());
    }
}
