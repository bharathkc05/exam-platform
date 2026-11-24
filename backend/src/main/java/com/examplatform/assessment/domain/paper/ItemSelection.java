package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** What a PaperItem draws (PRD PAP-2): one specific published version, or N questions from a filtered pool. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ItemSelection.Fixed.class, name = "FIXED"),
        @JsonSubTypes.Type(value = ItemSelection.Pool.class, name = "POOL")
})
public sealed interface ItemSelection permits ItemSelection.Fixed, ItemSelection.Pool {

    /** Number of questions this item contributes to an attempt. */
    int count();

    /** @param questionId a question version ID (pinned) */
    record Fixed(UUID questionId) implements ItemSelection {
        public Fixed {
            Objects.requireNonNull(questionId, "questionId");
        }

        @Override
        @JsonIgnore
        public int count() {
            return 1;
        }
    }

    /**
     * @param tagsAll    a question must carry every one of these tags
     * @param difficulty optional difficulty filter
     * @param count      questions to draw per attempt (N)
     */
    record Pool(UUID bankId, List<String> tagsAll, Difficulty difficulty, int count) implements ItemSelection {

        public static final int MAX_COUNT = 100;

        public Pool {
            Objects.requireNonNull(bankId, "bankId");
            tagsAll = QuestionContent.normalizeTags(tagsAll);
            if (count < 1 || count > MAX_COUNT) {
                throw new AssessmentRuleViolation("pool count must be within 1.." + MAX_COUNT);
            }
        }
    }
}
