package com.examplatform.assessment.domain.validation;

import java.util.ArrayList;
import java.util.List;

/** Outcome of validating question content: a list of field-level violations, empty when valid. */
public record ValidationResult(List<Violation> violations) {

    /** @param path JSON-style path of the offending field, e.g. {@code payload.options[2].text} */
    public record Violation(String path, String message) {
    }

    public ValidationResult {
        violations = List.copyOf(violations);
    }

    public boolean valid() {
        return violations.isEmpty();
    }

    /** Collects violations while a validator walks the content. */
    public static final class Builder {

        private final List<Violation> violations = new ArrayList<>();

        public Builder add(String path, String message) {
            violations.add(new Violation(path, message));
            return this;
        }

        public Builder addAll(String pathPrefix, List<Violation> nested) {
            for (Violation v : nested) {
                violations.add(new Violation(pathPrefix + v.path(), v.message()));
            }
            return this;
        }

        public ValidationResult build() {
            return new ValidationResult(violations);
        }
    }
}
