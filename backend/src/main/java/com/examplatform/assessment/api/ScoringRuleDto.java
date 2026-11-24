package com.examplatform.assessment.api;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Per-item scoring (PRD PAP-3): marks &gt; 0, 0 ≤ negativeMarks ≤ marks, scale 2. {@code multiPolicy} matters only
 * for MCQ_MULTI questions and defaults to ALL_OR_NOTHING.
 */
public record ScoringRuleDto(BigDecimal marks, BigDecimal negativeMarks, MultiPolicy multiPolicy) {

    public ScoringRuleDto {
        Objects.requireNonNull(marks, "marks");
        Objects.requireNonNull(negativeMarks, "negativeMarks");
        marks = marks.setScale(2, RoundingMode.HALF_UP);
        negativeMarks = negativeMarks.setScale(2, RoundingMode.HALF_UP);
        multiPolicy = multiPolicy == null ? MultiPolicy.ALL_OR_NOTHING : multiPolicy;
        if (marks.signum() <= 0 || negativeMarks.signum() < 0 || negativeMarks.compareTo(marks) > 0) {
            throw new IllegalArgumentException("require marks > 0 and 0 <= negativeMarks <= marks");
        }
    }
}
