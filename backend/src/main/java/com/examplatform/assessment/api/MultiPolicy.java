package com.examplatform.assessment.api;

/** PRD PAP-3: MCQ_MULTI scoring policy. */
public enum MultiPolicy {
    /** Full marks only for the exact correct set; negative marks if wrong. */
    ALL_OR_NOTHING,
    /** marks x correctSelected/totalCorrect; zero if any incorrect option is selected. */
    PARTIAL
}
