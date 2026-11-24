package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.domain.validation.ValidationResult;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One version of a logical question (PRD QB-4, ARCHITECTURE §3.1). Versions sharing a {@code lineageId} form the
 * question's history; at most one is DRAFT and at most one is current (the latest published). Published versions
 * are immutable here and in the database (trigger {@code protect_published_question}, invariant 5).
 */
@Entity
@Table(schema = "assessment", name = "questions")
public class Question {

    @Id
    private UUID id;

    @Column(name = "lineage_id", nullable = false, updatable = false)
    private UUID lineageId;

    @Column(name = "version_no", nullable = false, updatable = false)
    private int versionNo;

    @Column(name = "bank_id", nullable = false, updatable = false)
    private UUID bankId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private QuestionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private QuestionStatus status;

    @Column(name = "is_current", nullable = false)
    private boolean current;

    @Column(nullable = false)
    private String stem;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Difficulty difficulty;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] tags;

    @Column(name = "default_marks", nullable = false, precision = 8, scale = 2)
    private BigDecimal defaultMarks;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private QuestionPayload payload;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Version
    @Column(name = "row_version")
    private Long rowVersion;

    protected Question() {
    }

    private Question(UUID id, UUID lineageId, int versionNo, UUID bankId, QuestionContent content, UUID createdBy,
                     Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.lineageId = Objects.requireNonNull(lineageId, "lineageId");
        this.versionNo = versionNo;
        this.bankId = Objects.requireNonNull(bankId, "bankId");
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy");
        this.createdAt = now;
        this.status = QuestionStatus.DRAFT;
        apply(content);
    }

    /** Version 1 of a new question, as a DRAFT. The content must already be valid. */
    public static Question newDraft(UUID id, UUID bankId, QuestionContent content, UUID createdBy, Instant now) {
        return new Question(id, id, 1, bankId, content, createdBy, now);
    }

    /** PRD QB-4: editing a published question starts version n+1 as a DRAFT copied from this version. */
    public Question nextDraftVersion(UUID newId, int nextVersionNo, UUID author, Instant now) {
        if (nextVersionNo <= versionNo) {
            throw new AssessmentRuleViolation("next version must be greater than " + versionNo);
        }
        return new Question(newId, lineageId, nextVersionNo, bankId, content(), author, now);
    }

    /** Replaces the content of a DRAFT. */
    public void editDraft(QuestionContent content) {
        requireDraft();
        apply(content);
    }

    /**
     * Freezes this version (PRD QB-4). The caller must first clear the previous current version of the lineage so
     * the single-current index holds.
     */
    public void publish(ValidatorRegistry validators, Instant now) {
        requireDraft();
        ValidationResult result = validators.validate(content());
        if (!result.valid()) {
            throw new QuestionInvalidException(result);
        }
        this.status = QuestionStatus.PUBLISHED;
        this.publishedAt = now;
        this.current = true;
    }

    /** Clears the current flag when a newer version of the lineage is published. */
    public void supersede() {
        this.current = false;
    }

    /** Hides the question from new papers and pools; papers already using it keep it. */
    public void archive() {
        if (status != QuestionStatus.PUBLISHED) {
            throw new AssessmentRuleViolation("only published questions can be archived (status " + status + ")");
        }
        this.status = QuestionStatus.ARCHIVED;
    }

    public QuestionContent content() {
        return new QuestionContent(stem, difficulty, List.of(tags), defaultMarks, payload);
    }

    private void apply(QuestionContent content) {
        this.stem = content.stem();
        this.difficulty = content.difficulty();
        this.tags = content.tags().toArray(String[]::new);
        this.defaultMarks = content.defaultMarks();
        this.payload = content.payload();
        this.type = content.payload().type();
    }

    private void requireDraft() {
        if (status != QuestionStatus.DRAFT) {
            throw new AssessmentRuleViolation("question version " + id + " is " + status + " and immutable");
        }
    }

    public UUID id() {
        return id;
    }

    public UUID lineageId() {
        return lineageId;
    }

    public int versionNo() {
        return versionNo;
    }

    public UUID bankId() {
        return bankId;
    }

    public QuestionType type() {
        return type;
    }

    public QuestionStatus status() {
        return status;
    }

    public boolean isCurrent() {
        return current;
    }

    public QuestionPayload payload() {
        return payload;
    }

    public UUID createdBy() {
        return createdBy;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant publishedAt() {
        return publishedAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Question other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return Question.class.hashCode();
    }
}
