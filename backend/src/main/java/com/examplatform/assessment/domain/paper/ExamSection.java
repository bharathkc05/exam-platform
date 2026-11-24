package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** A sequential section of a paper (PRD PAP-1): FREE navigation inside, locked once left. */
@Entity
@Table(schema = "assessment", name = "paper_sections")
public class ExamSection {

    /** 1 minute to 24 hours. */
    public static final int MIN_DURATION_SECONDS = 60;
    public static final int MAX_DURATION_SECONDS = 86_400;

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "paper_id", nullable = false, updatable = false)
    private ExamPaper paper;

    @Column(nullable = false)
    private int ordinal;

    @Column(nullable = false)
    private String title;

    private String instructions;

    @Column(name = "duration_seconds")
    private Integer durationSeconds;

    @Column(name = "shuffle_items", nullable = false)
    private boolean shuffleItems;

    @OneToMany(mappedBy = "section", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("ordinal")
    private List<PaperItem> items = new ArrayList<>();

    protected ExamSection() {
    }

    ExamSection(UUID id, ExamPaper paper, int ordinal, PaperSpec.SectionSpec spec, Supplier<UUID> ids) {
        this.id = id;
        this.paper = paper;
        this.ordinal = ordinal;
        update(spec, ids);
    }

    void update(PaperSpec.SectionSpec spec, Supplier<UUID> ids) {
        if (spec.title() == null || spec.title().isBlank() || spec.title().length() > 200) {
            throw new AssessmentRuleViolation("section " + ordinal + ": title must be 1-200 characters");
        }
        if (spec.durationSeconds() != null
                && (spec.durationSeconds() < MIN_DURATION_SECONDS || spec.durationSeconds() > MAX_DURATION_SECONDS)) {
            throw new AssessmentRuleViolation("section " + ordinal + ": duration must be 1 minute to 24 hours");
        }
        this.title = spec.title().strip();
        this.instructions = spec.instructions() == null || spec.instructions().isBlank() ? null : spec.instructions().strip();
        this.durationSeconds = spec.durationSeconds();
        this.shuffleItems = spec.shuffleItems();
        for (int i = 0; i < spec.items().size(); i++) {
            if (i < items.size()) {
                items.get(i).update(spec.items().get(i));
            } else {
                items.add(new PaperItem(ids.get(), this, i + 1, spec.items().get(i)));
            }
        }
        while (items.size() > spec.items().size()) {
            items.removeLast();
        }
    }

    public UUID id() {
        return id;
    }

    public int ordinal() {
        return ordinal;
    }

    public String title() {
        return title;
    }

    public String instructions() {
        return instructions;
    }

    public Integer durationSeconds() {
        return durationSeconds;
    }

    public boolean shuffleItems() {
        return shuffleItems;
    }

    public List<PaperItem> items() {
        return List.copyOf(items);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ExamSection other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return ExamSection.class.hashCode();
    }
}
