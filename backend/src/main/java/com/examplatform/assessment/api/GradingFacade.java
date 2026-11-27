package com.examplatform.assessment.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Grading (PRD GRD-1..6, AD-5): answer keys never leave assessment; callers get scores only. Exam-scoped overrides
 * (GRD-6) are applied automatically.
 */
public interface GradingFacade {

    /**
     * @param answer {@code null} when the item was not answered (scores 0, PAP-3)
     */
    record GradeRequest(String itemKey, UUID paperItemId, UUID questionVersionId, Answer answer, ScoringRuleDto rule) {
        public GradeRequest {
            Objects.requireNonNull(itemKey, "itemKey");
            Objects.requireNonNull(paperItemId, "paperItemId");
            Objects.requireNonNull(questionVersionId, "questionVersionId");
            Objects.requireNonNull(rule, "rule");
        }
    }

    /**
     * @param explanation e.g. "2/3 blanks matched" (GRD-5); never reveals the key
     * @param overrideId  the exam-scoped override applied, if any
     */
    record ItemScore(String itemKey, BigDecimal awarded, BigDecimal max, String explanation, UUID overrideId) {
    }

    /**
     * GRD-6: a corrected answer key ({@code payloadOverride}, same JSON shape as authoring payloads) and/or scoring
     * rule for one paper item and question version, in one exam. Supersedes any earlier override for the same target.
     */
    record OverrideRequest(UUID examId, UUID paperId, UUID paperItemId, UUID questionVersionId, JsonNode payloadOverride,
                           ScoringRuleDto ruleOverride, String reason, UUID actorId) {
        public OverrideRequest {
            Objects.requireNonNull(examId, "examId");
            Objects.requireNonNull(paperId, "paperId");
            Objects.requireNonNull(paperItemId, "paperItemId");
            Objects.requireNonNull(questionVersionId, "questionVersionId");
            Objects.requireNonNull(actorId, "actorId");
        }
    }

    /** RES-2 key request for one delivered item. */
    record KeyRequest(String itemKey, UUID paperItemId, UUID questionVersionId) {
    }

    /**
     * RES-2 / invariant 2 exception: the correct answer of one item, for a released FULL_REVIEW result only. Option IDs
     * are stable IDs; the caller maps them to the candidate's opaque IDs and must never expose them.
     *
     * @param correctOptionIds MCQ only
     * @param trueFalse        TRUE_FALSE only
     * @param acceptedPerBlank FILL_BLANK only: accepted answers per blank (REGEX patterns as authored)
     */
    record AnswerKey(String itemKey, List<String> correctOptionIds, Boolean trueFalse, List<List<String>> acceptedPerBlank) {
        public AnswerKey {
            correctOptionIds = correctOptionIds == null ? List.of() : List.copyOf(correctOptionIds);
            acceptedPerBlank = acceptedPerBlank == null ? List.of() : acceptedPerBlank.stream().map(List::copyOf).toList();
        }
    }

    /** Correct answers in request order, honouring the exam's active overrides. Call only after results are released. */
    List<AnswerKey> releasedKeys(UUID examId, List<KeyRequest> requests);

    /** Scores in request order. */
    List<ItemScore> grade(UUID examId, List<GradeRequest> requests);

    /** @return the new override's ID; throws {@link OverrideRejectedException} if the target or content is invalid */
    UUID createOverride(OverrideRequest request);
}
