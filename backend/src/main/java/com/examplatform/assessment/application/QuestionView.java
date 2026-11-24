package com.examplatform.assessment.application;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Examiner view of one question version, including the answer key. Never returned to STUDENTs (PRD QB-6). */
public record QuestionView(UUID id, UUID lineageId, int versionNo, UUID bankId, QuestionType type, QuestionStatus status,
                           boolean current, String stem, Difficulty difficulty, List<String> tags, BigDecimal defaultMarks,
                           PayloadDto payload, UUID createdBy, Instant createdAt, Instant publishedAt) {

    public QuestionView {
        tags = List.copyOf(tags);
    }
}
