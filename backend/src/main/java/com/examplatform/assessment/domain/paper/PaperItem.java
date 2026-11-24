package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.MultiPolicy;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A slot in a section with its scoring rule (PRD PAP-2, PAP-3, PAP-4). */
@Entity
@Table(schema = "assessment", name = "paper_items")
public class PaperItem {

    public static final BigDecimal MAX_MARKS = new BigDecimal("1000");

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "section_id", nullable = false, updatable = false)
    private ExamSection section;

    @Column(nullable = false)
    private int ordinal;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private ItemSelection selection;

    @Column(nullable = false, precision = 8, scale = 2)
    private BigDecimal marks;

    @Column(name = "negative_marks", nullable = false, precision = 8, scale = 2)
    private BigDecimal negativeMarks;

    @Enumerated(EnumType.STRING)
    @Column(name = "multi_policy")
    private MultiPolicy multiPolicy;

    @Column(name = "shuffle_options", nullable = false)
    private boolean shuffleOptions;

    protected PaperItem() {
    }

    PaperItem(UUID id, ExamSection section, int ordinal, PaperSpec.ItemSpec spec) {
        this.id = id;
        this.section = section;
        this.ordinal = ordinal;
        update(spec);
    }

    void update(PaperSpec.ItemSpec spec) {
        Objects.requireNonNull(spec.selection(), "selection");
        BigDecimal newMarks = scale(spec.marks());
        BigDecimal newNegative = spec.negativeMarks() == null ? BigDecimal.ZERO.setScale(2) : scale(spec.negativeMarks());
        if (newMarks == null || newMarks.signum() <= 0 || newMarks.compareTo(MAX_MARKS) > 0) {
            throw new AssessmentRuleViolation("item " + ordinal + ": marks must be greater than 0 and at most " + MAX_MARKS);
        }
        if (newNegative.signum() < 0 || newNegative.compareTo(newMarks) > 0) {
            throw new AssessmentRuleViolation("item " + ordinal + ": negative marks must be within 0..marks");
        }
        this.selection = spec.selection();
        this.marks = newMarks;
        this.negativeMarks = newNegative;
        this.multiPolicy = spec.multiPolicy();
        this.shuffleOptions = spec.shuffleOptions();
    }

    public ScoringRuleDto rule() {
        return new ScoringRuleDto(marks, negativeMarks, multiPolicy);
    }

    private static BigDecimal scale(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }

    public UUID id() {
        return id;
    }

    public int ordinal() {
        return ordinal;
    }

    public ItemSelection selection() {
        return selection;
    }

    public BigDecimal marks() {
        return marks;
    }

    public BigDecimal negativeMarks() {
        return negativeMarks;
    }

    public MultiPolicy multiPolicy() {
        return multiPolicy;
    }

    public boolean shuffleOptions() {
        return shuffleOptions;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof PaperItem other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return PaperItem.class.hashCode();
    }
}
