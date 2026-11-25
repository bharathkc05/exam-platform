package com.examplatform.delivery.domain.answer;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * A candidate's answer to one item as sent by the client and stored in {@code delivery.answers.payload} (PRD SAV-1,
 * SAV-7). Option IDs are the per-attempt opaque IDs the candidate was shown (PRD SNP-4); grading maps them back
 * through the snapshot. CODE answers join in P3.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = AnswerPayload.Choice.class, name = "CHOICE"),
        @JsonSubTypes.Type(value = AnswerPayload.TrueFalse.class, name = "TRUE_FALSE"),
        @JsonSubTypes.Type(value = AnswerPayload.FillBlank.class, name = "FILL_BLANK")
})
public sealed interface AnswerPayload {

    /** MCQ_SINGLE / MCQ_MULTI: the selected opaque option IDs; empty means cleared. */
    record Choice(List<String> optionIds) implements AnswerPayload {
        public Choice {
            optionIds = optionIds == null ? List.of() : List.copyOf(optionIds);
        }
    }

    /** TRUE_FALSE: {@code null} means cleared. */
    record TrueFalse(Boolean value) implements AnswerPayload {
    }

    /** FILL_BLANK: one value per blank, in order; blank strings mean unanswered blanks. */
    record FillBlank(List<String> blanks) implements AnswerPayload {
        public FillBlank {
            // List.copyOf rejects nulls; a null blank is treated as empty.
            List<String> values = new ArrayList<>();
            if (blanks != null) {
                blanks.forEach(b -> values.add(b == null ? "" : b));
            }
            blanks = List.copyOf(values);
        }
    }
}
