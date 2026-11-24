package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.util.List;

/** TRUE_FALSE has only a boolean key, which is always well-formed; the stem is checked by the registry. */
public final class TrueFalseValidator implements QuestionValidator<TrueFalsePayload> {

    @Override
    public List<ValidationResult.Violation> validate(TrueFalsePayload payload) {
        return List.of();
    }
}
