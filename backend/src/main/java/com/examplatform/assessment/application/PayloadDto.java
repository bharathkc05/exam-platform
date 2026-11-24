package com.examplatform.assessment.application;

import com.examplatform.assessment.api.MatchMode;
import com.examplatform.assessment.api.SelectionMode;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;

/**
 * Examiner-facing question payload, discriminated by {@code kind} exactly like the stored JSON (PRD QB-2, QB-5).
 * Contains the answer key, so it is only ever returned by EXAMINER endpoints. CODE is added in P3.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PayloadDto.Mcq.class, name = "MCQ"),
        @JsonSubTypes.Type(value = PayloadDto.TrueFalse.class, name = "TRUE_FALSE"),
        @JsonSubTypes.Type(value = PayloadDto.FillBlank.class, name = "FILL_BLANK")
})
public sealed interface PayloadDto permits PayloadDto.Mcq, PayloadDto.TrueFalse, PayloadDto.FillBlank {

    /** @param options option {@code id} may be omitted for new options; the server assigns a stable one */
    record Mcq(SelectionMode mode, List<Option> options) implements PayloadDto {
        public Mcq {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    record Option(String id, String text, boolean correct) {
    }

    record TrueFalse(boolean correct) implements PayloadDto {
    }

    record FillBlank(List<Blank> blanks) implements PayloadDto {
        public FillBlank {
            blanks = blanks == null ? List.of() : List.copyOf(blanks);
        }
    }

    /** {@code trimWhitespace} and {@code collapseWhitespace} default to true when omitted (PRD QB-2). */
    record Blank(List<String> accepted, MatchMode mode, Boolean trimWhitespace, Boolean collapseWhitespace) {
        public Blank {
            accepted = accepted == null ? List.of() : List.copyOf(accepted);
        }
    }
}
