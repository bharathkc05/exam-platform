package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.MatchMode;
import com.examplatform.assessment.api.QuestionType;
import java.util.List;
import java.util.Objects;

/** FILL_BLANK (PRD QB-2): 1–5 blanks, each with accepted answers and a match mode. */
public record FibPayload(List<FibBlank> blanks) implements QuestionPayload {

    public FibPayload {
        blanks = blanks == null ? List.of() : List.copyOf(blanks);
    }

    @Override
    public QuestionType type() {
        return QuestionType.FILL_BLANK;
    }

    /**
     * @param trimWhitespace     strip leading/trailing whitespace before matching (default true)
     * @param collapseWhitespace replace inner whitespace runs with one space before matching (default true)
     */
    public record FibBlank(List<String> accepted, MatchMode mode, boolean trimWhitespace, boolean collapseWhitespace) {
        public FibBlank {
            Objects.requireNonNull(mode, "mode");
            accepted = accepted == null ? List.of() : List.copyOf(accepted);
        }
    }
}
