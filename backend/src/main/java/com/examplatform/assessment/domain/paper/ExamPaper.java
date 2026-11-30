package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.PaperStatus;
import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Aggregate root of a paper: ordered sections of PaperItems (PRD PAP-1..4, ARCHITECTURE §3.3). Editable as a whole
 * while DRAFT; frozen (immutable) once an exam using it is published (PRD EXM-4).
 */
@Entity
@Table(schema = "assessment", name = "papers")
public class ExamPaper {

    public static final int MAX_SECTIONS = 10;
    public static final int MAX_ITEMS_PER_SECTION = 200;
    /** Questions one attempt may receive; also bounds pool assignment. */
    public static final int MAX_QUESTIONS = 500;

    @Id
    private UUID id;

    @Column(nullable = false)
    private String title;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private UUID ownerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaperStatus status;

    @Column(name = "frozen_at")
    private Instant frozenAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Version
    private Long version;

    @OneToMany(mappedBy = "paper", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("ordinal")
    private List<ExamSection> sections = new ArrayList<>();

    protected ExamPaper() {
    }

    private ExamPaper(UUID id, UUID ownerId, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.status = PaperStatus.DRAFT;
        this.createdAt = now;
    }

    public static ExamPaper create(UUID id, UUID ownerId, PaperSpec spec, Supplier<UUID> ids, Instant now) {
        ExamPaper paper = new ExamPaper(id, ownerId, now);
        paper.restructure(spec, ids);
        return paper;
    }

    /**
     * Replaces title, sections and items. Existing rows are updated in place by position (keeping their IDs)
     * because Hibernate flushes inserts before deletes, which would collide on the unique ordinals.
     */
    public void restructure(PaperSpec spec, Supplier<UUID> ids) {
        requireDraft();
        if (spec.title() == null || spec.title().isBlank() || spec.title().length() > 200) {
            throw new AssessmentRuleViolation("paper title must be 1-200 characters");
        }
        if (spec.sections().isEmpty() || spec.sections().size() > MAX_SECTIONS) {
            throw new AssessmentRuleViolation("a paper has 1 to " + MAX_SECTIONS + " sections");
        }
        this.title = spec.title().strip();
        for (int s = 0; s < spec.sections().size(); s++) {
            PaperSpec.SectionSpec sectionSpec = spec.sections().get(s);
            if (sectionSpec.items().isEmpty() || sectionSpec.items().size() > MAX_ITEMS_PER_SECTION) {
                throw new AssessmentRuleViolation("section " + (s + 1) + " needs 1 to " + MAX_ITEMS_PER_SECTION + " items");
            }
            if (s < sections.size()) {
                sections.get(s).update(sectionSpec, ids);
            } else {
                sections.add(new ExamSection(ids.get(), this, s + 1, sectionSpec, ids));
            }
        }
        while (sections.size() > spec.sections().size()) {
            sections.removeLast();
        }
        if (itemCount() > MAX_QUESTIONS) {
            throw new AssessmentRuleViolation("a paper gives at most " + MAX_QUESTIONS + " questions per attempt");
        }
    }

    /** PRD EXM-4: from now on the structure and every reference are immutable. */
    public void freeze(Instant now) {
        requireDraft();
        this.status = PaperStatus.FROZEN;
        this.frozenAt = now;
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

    public boolean isFrozen() {
        return status == PaperStatus.FROZEN;
    }

    public boolean isOwnedBy(UUID userId) {
        return ownerId.equals(userId);
    }

    /** Questions per attempt (a POOL of N counts N). */
    public int itemCount() {
        return sections.stream().flatMap(s -> s.items().stream()).mapToInt(i -> i.selection().count()).sum();
    }

    /** Maximum attainable score: sum of marks × questions drawn. */
    public BigDecimal totalMarks() {
        return sections.stream().flatMap(s -> s.items().stream())
                .map(i -> i.marks().multiply(BigDecimal.valueOf(i.selection().count())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void requireDraft() {
        if (status == PaperStatus.FROZEN) {
            throw new AssessmentRuleViolation("paper " + id + " is frozen");
        }
    }

    public UUID id() {
        return id;
    }

    public String title() {
        return title;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public PaperStatus status() {
        return status;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public List<ExamSection> sections() {
        return List.copyOf(sections);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ExamPaper other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return ExamPaper.class.hashCode();
    }
}
