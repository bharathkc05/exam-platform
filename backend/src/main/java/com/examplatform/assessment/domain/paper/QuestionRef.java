package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What paper validation and resolution need to know about a question version: identity, lineage (two versions of
 * one question are "the same question", PRD SNP-1), type, status and stable option IDs. Never the answer key.
 */
public record QuestionRef(UUID versionId, UUID lineageId, QuestionType type, QuestionStatus status,
                          List<String> optionIds) {

    public QuestionRef {
        Objects.requireNonNull(versionId, "versionId");
        Objects.requireNonNull(lineageId, "lineageId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        optionIds = optionIds == null ? List.of() : List.copyOf(optionIds);
    }

    public boolean isMcq() {
        return type == QuestionType.MCQ_SINGLE || type == QuestionType.MCQ_MULTI;
    }
}
