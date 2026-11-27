package com.examplatform.proctoring.domain;

/** A review-case rule failed (PRD REV-4, REV-5, §7.3); mapped to 409 with the case status. */
public class ReviewRuleViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ReviewRuleViolation(String message) {
        super(message);
    }
}
