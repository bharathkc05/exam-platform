package com.examplatform.assessment.api;

/** Lifecycle of one question version (PRD QB-4). */
public enum QuestionStatus {
    DRAFT,
    PUBLISHED,
    /** Hidden from new papers and pools; still valid for papers that already use it. */
    ARCHIVED
}
