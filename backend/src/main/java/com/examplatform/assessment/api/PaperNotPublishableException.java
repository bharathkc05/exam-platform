package com.examplatform.assessment.api;

/** Thrown by {@link PaperFacade#freeze} when the paper fails {@link PaperFacade#validateForPublish}. */
public class PaperNotPublishableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient PaperValidation validation;

    public PaperNotPublishableException(PaperValidation validation) {
        super("paper is not publishable: " + validation.problems().size() + " problem(s)");
        this.validation = validation;
    }

    public PaperValidation validation() {
        return validation;
    }
}
