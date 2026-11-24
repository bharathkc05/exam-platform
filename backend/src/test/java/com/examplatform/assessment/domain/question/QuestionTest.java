package com.examplatform.assessment.domain.question;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class QuestionTest {

    private static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");
    private final ValidatorRegistry validators = ValidatorRegistry.standard();

    private static QuestionContent mcq(boolean multi) {
        return new QuestionContent("Pick", Difficulty.MEDIUM, List.of("t"), BigDecimal.ONE, new McqPayload(
                multi ? SelectionMode.MULTI : SelectionMode.SINGLE,
                List.of(new McqPayload.McqOption("a", "A", true), new McqPayload.McqOption("b", "B", false))));
    }

    @Test
    @DisplayName("QB-4: version 1 starts as DRAFT; publishing freezes it and makes it current")
    void publishLifecycle() {
        Question q = Question.newDraft(UUID.randomUUID(), UUID.randomUUID(), mcq(false), UUID.randomUUID(), NOW);
        assertThat(q.versionNo()).isEqualTo(1);
        assertThat(q.lineageId()).isEqualTo(q.id());
        assertThat(q.type()).isEqualTo(QuestionType.MCQ_SINGLE);

        q.publish(validators, NOW);

        assertThat(q.status()).isEqualTo(QuestionStatus.PUBLISHED);
        assertThat(q.isCurrent()).isTrue();
        assertThatThrownBy(() -> q.editDraft(mcq(true))).isInstanceOf(AssessmentRuleViolation.class);
        assertThatThrownBy(() -> q.publish(validators, NOW)).isInstanceOf(AssessmentRuleViolation.class);
    }

    @Test
    @DisplayName("QB-4: editing a published question creates version n+1 as a DRAFT with the same lineage")
    void nextVersion() {
        Question v1 = Question.newDraft(UUID.randomUUID(), UUID.randomUUID(), mcq(false), UUID.randomUUID(), NOW);
        v1.publish(validators, NOW);

        Question v2 = v1.nextDraftVersion(UUID.randomUUID(), 2, UUID.randomUUID(), NOW);
        v2.editDraft(mcq(true));

        assertThat(v2.lineageId()).isEqualTo(v1.lineageId());
        assertThat(v2.status()).isEqualTo(QuestionStatus.DRAFT);
        assertThat(v2.type()).isEqualTo(QuestionType.MCQ_MULTI);
        assertThat(v1.type()).as("published version untouched").isEqualTo(QuestionType.MCQ_SINGLE);
    }

    @Test
    @DisplayName("QB-3: invalid content cannot be published")
    void invalidCannotPublish() {
        QuestionContent invalid = new QuestionContent("Pick", Difficulty.EASY, List.of(), BigDecimal.ONE,
                new McqPayload(SelectionMode.SINGLE, List.of(new McqPayload.McqOption("a", "A", true))));
        Question q = Question.newDraft(UUID.randomUUID(), UUID.randomUUID(), invalid, UUID.randomUUID(), NOW);
        assertThatThrownBy(() -> q.publish(validators, NOW)).isInstanceOf(QuestionInvalidException.class);
        assertThat(q.status()).isEqualTo(QuestionStatus.DRAFT);
    }

    @Test
    @DisplayName("QB-4: only published versions can be archived")
    void archive() {
        Question q = Question.newDraft(UUID.randomUUID(), UUID.randomUUID(), mcq(false), UUID.randomUUID(), NOW);
        assertThatThrownBy(q::archive).isInstanceOf(AssessmentRuleViolation.class);
        q.publish(validators, NOW);
        q.archive();
        assertThat(q.status()).isEqualTo(QuestionStatus.ARCHIVED);
    }
}
