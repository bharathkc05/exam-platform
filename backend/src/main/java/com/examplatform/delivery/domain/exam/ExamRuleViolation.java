package com.examplatform.delivery.domain.exam;

/** A delivery domain rule was violated (illegal exam transition, invalid configuration). */
public class ExamRuleViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ExamRuleViolation(String message) {
        super(message);
    }
}
