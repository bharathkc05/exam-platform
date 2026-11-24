package com.examplatform.shared.web;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 400 {@code VALIDATION_FAILED} carrying field-level errors, rendered in the problem's {@code errors} member the
 * same way as bean-validation failures.
 */
public class ValidationFailedException extends ApiException {

    private static final long serialVersionUID = 1L;

    /** @param field JSON-style path, e.g. {@code payload.options[2].text} */
    public record FieldError(String field, String message) {
    }

    private final transient List<FieldError> errors;

    public ValidationFailedException(String detail, List<FieldError> errors) {
        super(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, detail);
        this.errors = List.copyOf(errors);
    }

    public List<FieldError> errors() {
        return errors;
    }
}
