package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.SelectionMode;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** MCQ_SINGLE / MCQ_MULTI (PRD QB-2): 2–10 options with stable IDs. */
public record McqPayload(SelectionMode mode, List<McqOption> options) implements QuestionPayload {

    public McqPayload {
        Objects.requireNonNull(mode, "mode");
        options = options == null ? List.of() : List.copyOf(options);
    }

    @Override
    public QuestionType type() {
        return mode == SelectionMode.SINGLE ? QuestionType.MCQ_SINGLE : QuestionType.MCQ_MULTI;
    }

    @JsonIgnore
    public Set<String> correctIds() {
        return options.stream().filter(McqOption::correct).map(McqOption::id).collect(Collectors.toUnmodifiableSet());
    }

    @JsonIgnore
    public List<String> optionIds() {
        return options.stream().map(McqOption::id).toList();
    }

    /** @param id stable option ID, unique within the question and kept across versions */
    public record McqOption(String id, String text, boolean correct) {
    }
}
