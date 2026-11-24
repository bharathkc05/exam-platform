package com.examplatform.assessment.api;

import java.util.List;

/** Result of a publish-readiness check (PRD EXM-4, PAP-2). */
public record PaperValidation(List<Problem> problems) {

    /**
     * @param sectionOrdinal 1-based section, or {@code null} for paper-level problems
     * @param itemOrdinal    1-based item within the section, or {@code null}
     */
    public record Problem(Integer sectionOrdinal, Integer itemOrdinal, String message) {
    }

    public PaperValidation {
        problems = List.copyOf(problems);
    }

    public boolean valid() {
        return problems.isEmpty();
    }
}
