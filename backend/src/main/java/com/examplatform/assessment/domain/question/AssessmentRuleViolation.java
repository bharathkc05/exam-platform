package com.examplatform.assessment.domain.question;

/** An assessment domain rule was violated (e.g. editing a published version, freezing twice). */
public class AssessmentRuleViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AssessmentRuleViolation(String message) {
        super(message);
    }
}
