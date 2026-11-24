package com.examplatform.assessment.api;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * @param itemCount  questions an attempt receives (a POOL item of count N counts N)
 * @param totalMarks maximum score of an attempt
 */
public record PaperSummary(UUID id, String title, UUID ownerId, PaperStatus status, int sectionCount, int itemCount,
                           BigDecimal totalMarks) {
}
