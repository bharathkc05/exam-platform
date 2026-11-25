package com.examplatform.assessment.domain.grading;

import com.examplatform.assessment.api.Answer.McqAnswer;
import com.examplatform.assessment.api.Answer.TrueFalseAnswer;
import com.examplatform.assessment.api.MultiPolicy;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/** PRD GRD-2 / PAP-3 rules for single choice, true/false and multiple choice. */
final class ChoiceStrategies {

    private ChoiceStrategies() {
    }

    /** MCQ_SINGLE: correct → marks; incorrect → −negativeMarks. */
    static final class SingleChoice implements GradingStrategy<McqPayload, McqAnswer> {
        @Override
        public GradeResult grade(McqPayload payload, McqAnswer answer, ScoringRuleDto rule) {
            boolean correct = answer.selectedIds().size() == 1 && payload.correctIds().containsAll(answer.selectedIds());
            return correct ? new GradeResult(rule.marks(), rule.marks(), "Correct")
                    : new GradeResult(rule.negativeMarks().negate(), rule.marks(), "Incorrect");
        }
    }

    /** TRUE_FALSE: correct → marks; incorrect → −negativeMarks. */
    static final class TrueFalse implements GradingStrategy<TrueFalsePayload, TrueFalseAnswer> {
        @Override
        public GradeResult grade(TrueFalsePayload payload, TrueFalseAnswer answer, ScoringRuleDto rule) {
            return payload.correct() == answer.value() ? new GradeResult(rule.marks(), rule.marks(), "Correct")
                    : new GradeResult(rule.negativeMarks().negate(), rule.marks(), "Incorrect");
        }
    }

    /**
     * MCQ_MULTI per PAP-3. ALL_OR_NOTHING: the exact correct set → marks, anything else → −negativeMarks. PARTIAL:
     * marks × correctSelected/totalCorrect, zero if any incorrect option is selected; never negative.
     */
    static final class MultiChoice implements GradingStrategy<McqPayload, McqAnswer> {
        @Override
        public GradeResult grade(McqPayload payload, McqAnswer answer, ScoringRuleDto rule) {
            Set<String> correct = payload.correctIds();
            Set<String> selected = answer.selectedIds();
            long right = selected.stream().filter(correct::contains).count();
            boolean anyWrong = selected.stream().anyMatch(id -> !correct.contains(id));
            String explanation = right + "/" + correct.size() + " correct options selected"
                    + (anyWrong ? ", including an incorrect option" : "");
            if (rule.multiPolicy() == MultiPolicy.PARTIAL) {
                if (anyWrong || correct.isEmpty()) {
                    return new GradeResult(BigDecimal.ZERO, rule.marks(), explanation);
                }
                BigDecimal awarded = rule.marks().multiply(BigDecimal.valueOf(right))
                        .divide(BigDecimal.valueOf(correct.size()), 2, RoundingMode.HALF_UP);
                return new GradeResult(awarded, rule.marks(), explanation);
            }
            return selected.equals(correct) ? new GradeResult(rule.marks(), rule.marks(), "Correct")
                    : new GradeResult(rule.negativeMarks().negate(), rule.marks(), explanation);
        }
    }
}
