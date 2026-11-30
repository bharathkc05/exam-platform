package com.examplatform.assessment.domain.question;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A named collection of questions owned by one examiner (PRD QB-1). */
@Entity
@Table(schema = "assessment", name = "question_banks")
public class QuestionBank {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private UUID ownerId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Version
    private Long version;

    protected QuestionBank() {
    }

    public QuestionBank(UUID id, String name, String description, UUID ownerId, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        applyName(name, description);
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.createdAt = now;
    }

    public void rename(String newName, String newDescription) {
        applyName(newName, newDescription);
    }

    private void applyName(String newName, String newDescription) {
        if (newName == null || newName.isBlank() || newName.length() > 200) {
            throw new AssessmentRuleViolation("bank name must be 1-200 characters");
        }
        this.name = newName.trim();
        this.description = newDescription == null || newDescription.isBlank() ? null : newDescription.trim();
    }

    /** PRD QB-8 / PAP-5: hidden from lists and pickers; still valid wherever it is already used. */
    public void archive(Instant now) {
        if (archivedAt == null) {
            archivedAt = now;
        }
    }

    public void restore() {
        archivedAt = null;
    }

    public Instant archivedAt() {
        return archivedAt;
    }

    public boolean isOwnedBy(UUID userId) {
        return ownerId.equals(userId);
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public Instant createdAt() {
        return createdAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof QuestionBank other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return QuestionBank.class.hashCode();
    }
}
