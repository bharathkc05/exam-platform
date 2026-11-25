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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** CLAUDE.md §7: every state × command, against the PRD §7.1 table. */
class AttemptTransitionsTest {

    /** PRD §7.1, written out independently of the production table. */
    private static final Map<AttemptState, Map<AttemptCommand, AttemptState>> EXPECTED = Map.of(
            NOT_STARTED, Map.of(PASS_CHECK, READY),
            READY, Map.of(PASS_CHECK, READY, START, IN_PROGRESS),
            IN_PROGRESS, Map.of(PAUSE, PAUSED_BY_PROCTOR, SUBMIT, SUBMITTED, AUTO_SUBMIT, AUTO_SUBMITTED,
                    TERMINATE, TERMINATED),
            PAUSED_BY_PROCTOR, Map.of(RESUME, IN_PROGRESS, TERMINATE, TERMINATED),
            SUBMITTED, Map.of(BEGIN_GRADING, GRADING),
            AUTO_SUBMITTED, Map.of(BEGIN_GRADING, GRADING),
            TERMINATED, Map.of(BEGIN_GRADING, GRADING),
            GRADING, Map.of(COMPLETE_GRADING, GRADED),
            GRADED, Map.of(REGRADE, GRADING));

    static Stream<Arguments> everyPair() {
        return EnumSet.allOf(AttemptState.class).stream()
                .flatMap(state -> EnumSet.allOf(AttemptCommand.class).stream().map(cmd -> Arguments.of(state, cmd)));
    }

    @ParameterizedTest(name = "{0} × {1}")
    @MethodSource("everyPair")
    @DisplayName("PRD §7.1: each (state, command) pair is allowed exactly as the table says; all others are rejected")
    void matrix(AttemptState from, AttemptCommand command) {
        AttemptState expected = EXPECTED.get(from).get(command);
        if (expected != null) {
            assertThat(AttemptTransitions.next(from, command)).isEqualTo(expected);
            assertThat(AttemptTransitions.allowed(from)).contains(command);
        } else {
            assertThatThrownBy(() -> AttemptTransitions.next(from, command))
                    .isInstanceOf(IllegalTransitionException.class)
                    .satisfies(e -> assertThat(((IllegalTransitionException) e).from()).isEqualTo(from));
            assertThat(AttemptTransitions.allowed(from)).doesNotContain(command);
        }
    }

    @Test
    @DisplayName("PRD §7.1: SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING and GRADED are candidate-terminal")
    void candidateTerminal() {
        assertThat(EnumSet.allOf(AttemptState.class).stream().filter(AttemptState::isCandidateTerminal))
                .containsExactlyInAnyOrder(SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED);
        assertThat(EXPECTED).hasSize(AttemptState.values().length);
    }
}
