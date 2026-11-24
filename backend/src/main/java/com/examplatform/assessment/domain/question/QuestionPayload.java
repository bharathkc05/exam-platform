package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.QuestionType;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * Type-specific question content including the answer key (ARCHITECTURE §3.1). Stored as JSONB discriminated by
 * {@code kind}; a DB CHECK keeps {@code questions.type} consistent with it. Never exposed to candidates (PRD QB-6).
 * CODE joins this hierarchy in P3.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = McqPayload.class, name = "MCQ"),
        @JsonSubTypes.Type(value = TrueFalsePayload.class, name = "TRUE_FALSE"),
        @JsonSubTypes.Type(value = FibPayload.class, name = "FILL_BLANK")
})
public sealed interface QuestionPayload permits McqPayload, TrueFalsePayload, FibPayload {

    QuestionType type();
}
