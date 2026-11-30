package com.examplatform.assessment.application;

import com.examplatform.assessment.api.MultiPolicy;
import com.examplatform.assessment.api.PaperStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Examiner view of a paper with its structure and totals. */
public record PaperView(UUID id, String title, UUID ownerId, PaperStatus status, int itemCount, BigDecimal totalMarks,
                        Instant createdAt, List<Section> sections, Instant archivedAt) {

    public PaperView {
        sections = List.copyOf(sections);
    }

    public record Section(UUID id, int ordinal, String title, String instructions, Integer durationSeconds,
                          boolean shuffleItems, List<Item> items) {
        public Section {
            items = List.copyOf(items);
        }
    }

    public record Item(UUID id, int ordinal, PaperInput.Selection selection, BigDecimal marks, BigDecimal negativeMarks,
                       MultiPolicy multiPolicy, boolean shuffleOptions) {
    }
}
