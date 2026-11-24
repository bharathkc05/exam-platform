package com.examplatform.assessment.api;

import java.util.List;
import java.util.UUID;

/**
 * What a candidate may see of a question (PRD QB-6). Options keep their stable IDs here; delivery replaces them
 * with per-attempt opaque IDs before rendering (PRD SNP-4, ARCHITECTURE §5.3 {@code qv:} cache).
 *
 * @param options    MCQ options in authored order; empty for other types
 * @param blankCount number of blanks for FILL_BLANK; 0 otherwise
 */
public record StudentQuestionView(UUID questionVersionId, QuestionType type, String stem, List<Option> options,
                                  int blankCount) {

    public StudentQuestionView {
        options = List.copyOf(options);
    }

    /** An option as shown to candidates: text only, never correctness. */
    public record Option(String id, String text) {
    }
}
