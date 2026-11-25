package com.examplatform.assessment.api;

import java.util.List;
import java.util.Set;

/**
 * A candidate's answer as graded (ARCHITECTURE §3.2). Option IDs are the question's stable IDs; delivery maps the
 * per-attempt opaque IDs back through the snapshot before grading. CODE answers join in P3.
 */
public sealed interface Answer {

    /** MCQ_SINGLE / MCQ_MULTI. */
    record McqAnswer(Set<String> selectedIds) implements Answer {
        public McqAnswer {
            selectedIds = Set.copyOf(selectedIds);
        }
    }

    record TrueFalseAnswer(boolean value) implements Answer {
    }

    /** One value per blank, in order. */
    record FibAnswer(List<String> values) implements Answer {
        public FibAnswer {
            values = List.copyOf(values);
        }
    }
}
