package com.examplatform.delivery.domain.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AnswerRulesTest {

    private static final ScoringRuleDto RULE = new ScoringRuleDto(BigDecimal.ONE, BigDecimal.ZERO, null);

    private static SnapshotContent.Item item(QuestionType type, List<String> options) {
        return new SnapshotContent.Item("k-0", UUID.randomUUID(), UUID.randomUUID(), type, RULE, options,
                Map.of());
    }

    @Test
    @DisplayName("SAV-7: single choice takes at most one delivered option; an empty selection is a cleared answer")
    void singleChoice() {
        SnapshotContent.Item mcq = item(QuestionType.MCQ_SINGLE, List.of("x1", "x2"));
        assertThat(AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of("x2")))).isTrue();
        assertThat(AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of()))).isFalse();
        assertThatThrownBy(() -> AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of("x1", "x2"))))
                .isInstanceOf(InvalidAnswerException.class);
    }

    @Test
    @DisplayName("SAV-7 / F20: option IDs must belong to the item's delivered set (stable IDs or other items' IDs are refused)")
    void deliveredOptionsOnly() {
        SnapshotContent.Item mcq = item(QuestionType.MCQ_MULTI, List.of("x1", "x2", "x3"));
        assertThat(AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of("x1", "x3")))).isTrue();
        assertThatThrownBy(() -> AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of("oabcdefgh"))))
                .isInstanceOf(InvalidAnswerException.class);
        assertThatThrownBy(() -> AnswerRules.validate(mcq, 0, new AnswerPayload.Choice(List.of("x1", "x1"))))
                .isInstanceOf(InvalidAnswerException.class);
    }

    @Test
    @DisplayName("SAV-7: FIB blank count must match and each value is at most 500 characters")
    void fillBlank() {
        SnapshotContent.Item fib = item(QuestionType.FILL_BLANK, List.of());
        assertThat(AnswerRules.validate(fib, 2, new AnswerPayload.FillBlank(List.of("a", "")))).isTrue();
        assertThat(AnswerRules.validate(fib, 2, new AnswerPayload.FillBlank(Arrays.asList(" ", null)))).isFalse();
        assertThatThrownBy(() -> AnswerRules.validate(fib, 2, new AnswerPayload.FillBlank(List.of("a"))))
                .isInstanceOf(InvalidAnswerException.class);
        assertThatThrownBy(() -> AnswerRules.validate(fib, 1, new AnswerPayload.FillBlank(List.of("x".repeat(501)))))
                .isInstanceOf(InvalidAnswerException.class);
        assertThat(AnswerRules.validate(fib, 1, new AnswerPayload.FillBlank(List.of("x".repeat(500))))).isTrue();
    }

    @Test
    @DisplayName("SAV-7: the payload kind must match the item type; true/false null means cleared")
    void kindMismatch() {
        SnapshotContent.Item tf = item(QuestionType.TRUE_FALSE, List.of());
        assertThat(AnswerRules.validate(tf, 0, new AnswerPayload.TrueFalse(false))).isTrue();
        assertThat(AnswerRules.validate(tf, 0, new AnswerPayload.TrueFalse(null))).isFalse();
        assertThatThrownBy(() -> AnswerRules.validate(tf, 0, new AnswerPayload.Choice(List.of())))
                .isInstanceOf(InvalidAnswerException.class);
        assertThatThrownBy(() -> AnswerRules.validate(tf, 0, null)).isInstanceOf(InvalidAnswerException.class);
    }
}
