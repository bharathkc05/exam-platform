package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.domain.validation.ValidationResult;

/** The question content failed its type's validator (PRD QB-3). */
public class QuestionInvalidException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient ValidationResult result;

    public QuestionInvalidException(ValidationResult result) {
        super("question content is invalid: " + result.violations().size() + " violation(s)");
        this.result = result;
    }

    public ValidationResult result() {
        return result;
    }
}
