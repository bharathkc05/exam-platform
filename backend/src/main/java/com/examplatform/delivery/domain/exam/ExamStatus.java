package com.examplatform.delivery.domain.exam;

/** Exam lifecycle (PRD §7.2). */
public enum ExamStatus {
    DRAFT,
    SCHEDULED,
    OPEN,
    CLOSED,
    RESULTS_RELEASED,
    ARCHIVED,
    CANCELLED
}
