package com.examplatform.assessment.application;

import com.examplatform.assessment.api.Difficulty;
import java.math.BigDecimal;
import java.util.List;

/** Authored question content (PRD QB-1); validated by the type's QuestionValidator (PRD QB-3). */
public record QuestionInput(String stem, Difficulty difficulty, List<String> tags, BigDecimal defaultMarks,
                            PayloadDto payload) {

    public QuestionInput {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
