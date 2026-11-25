package com.examplatform.assessment.api;

import java.util.List;

/** GRD-6: the override does not fit the paper item or the question (wrong item, type, options or invalid key). */
public class OverrideRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> problems;

    public OverrideRejectedException(List<String> problems) {
        super(String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
