package com.examplatform.assessment.domain.grading;

import com.examplatform.assessment.api.Answer;
import com.examplatform.assessment.api.Answer.FibAnswer;
import com.examplatform.assessment.api.Answer.McqAnswer;
import com.examplatform.assessment.api.Answer.TrueFalseAnswer;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.QuestionPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.util.function.Consumer;

/**
 * Dispatches an answer to the strategy for its question type with record patterns (ARCHITECTURE §3.2, PRD GRD-1/2).
 * Unanswered items score 0, never negative (PAP-3). Pure: no framework.
 */
public final class GradingEngine {

    private final GradingStrategy<McqPayload, McqAnswer> single = new ChoiceStrategies.SingleChoice();
    private final GradingStrategy<McqPayload, McqAnswer> multi = new ChoiceStrategies.MultiChoice();
    private final GradingStrategy<TrueFalsePayload, TrueFalseAnswer> trueFalse = new ChoiceStrategies.TrueFalse();
    private final GradingStrategy<FibPayload, FibAnswer> fillBlank;

    /** @param regexTimeouts receives a short note whenever a REGEX blank hit the 50 ms cap (GRD-2: logged) */
    public GradingEngine(Consumer<String> regexTimeouts) {
        this.fillBlank = new FillBlankStrategy(regexTimeouts);
    }

    private record Input(QuestionPayload payload, Answer answer) {
    }

    /** @param answer {@code null} for an unanswered item */
    public GradeResult grade(QuestionPayload payload, Answer answer, ScoringRuleDto rule) {
        if (answer == null || isEmpty(answer)) {
            return GradeResult.unanswered(rule.marks());
        }
        return switch (new Input(payload, answer)) {
            case Input(McqPayload p, McqAnswer a) when p.mode() == SelectionMode.SINGLE -> single.grade(p, a, rule);
            case Input(McqPayload p, McqAnswer a) -> multi.grade(p, a, rule);
            case Input(TrueFalsePayload p, TrueFalseAnswer a) -> trueFalse.grade(p, a, rule);
            case Input(FibPayload p, FibAnswer a) -> fillBlank.grade(p, a, rule);
            default -> throw new AnswerTypeMismatchException(payload.type() + " cannot be graded with "
                    + answer.getClass().getSimpleName());
        };
    }

    private static boolean isEmpty(Answer answer) {
        return switch (answer) {
            case McqAnswer a -> a.selectedIds().isEmpty();
            case TrueFalseAnswer a -> false;
            case FibAnswer a -> a.values().stream().allMatch(v -> v == null || v.isBlank());
        };
    }

    /** The answer's kind does not fit the question type; a data error, never the candidate's fault. */
    public static class AnswerTypeMismatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        AnswerTypeMismatchException(String message) {
            super(message);
        }
    }
}
