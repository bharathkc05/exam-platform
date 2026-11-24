package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.QuestionType;

/** TRUE_FALSE (PRD QB-2). Options are never shuffled (PRD PAP-4). */
public record TrueFalsePayload(boolean correct) implements QuestionPayload {

    @Override
    public QuestionType type() {
        return QuestionType.TRUE_FALSE;
    }
}
