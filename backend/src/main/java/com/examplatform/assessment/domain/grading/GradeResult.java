package com.examplatform.assessment.domain.grading;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** One item's score (PRD GRD-5): awarded (may be negative), max, and an explanation that never reveals the key. */
public record GradeResult(BigDecimal awarded, BigDecimal max, String explanation) {

    public GradeResult {
        awarded = awarded.setScale(2, RoundingMode.HALF_UP);
        max = max.setScale(2, RoundingMode.HALF_UP);
    }

    static GradeResult unanswered(BigDecimal max) {
        return new GradeResult(BigDecimal.ZERO, max, "Not answered");
    }
}
