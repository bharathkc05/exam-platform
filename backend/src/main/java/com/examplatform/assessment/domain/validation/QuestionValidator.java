package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.domain.question.QuestionPayload;
import java.util.List;

/**
 * Type-specific authoring rules (PRD QB-3, ARCHITECTURE §3.1). One implementation per payload type; the
 * {@link ValidatorRegistry} selects it with an exhaustive switch over the sealed payload hierarchy.
 */
public interface QuestionValidator<P extends QuestionPayload> {

    /** @return violations with paths relative to the payload (e.g. {@code options[1].text}) */
    List<ValidationResult.Violation> validate(P payload);
}
