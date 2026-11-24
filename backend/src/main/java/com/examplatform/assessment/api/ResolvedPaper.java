package com.examplatform.assessment.api;

import java.util.List;
import java.util.UUID;

/**
 * One attempt's concrete paper (PRD SNP-1/2): pinned question versions, final item order and option permutation.
 * Contains stable option IDs, so it is an internal contract: delivery maps them to per-attempt opaque IDs before
 * anything reaches a candidate (PRD SNP-4).
 */
public record ResolvedPaper(UUID paperId, long seed, List<Section> sections) {

    public ResolvedPaper {
        sections = List.copyOf(sections);
    }

    /** @param durationSeconds section time limit, or {@code null} for untimed sections */
    public record Section(int ordinal, String title, String instructions, Integer durationSeconds, List<Item> items) {
        public Section {
            items = List.copyOf(items);
        }
    }

    /**
     * @param itemKey            stable key of this slot within the attempt ({@code paperItemId-k})
     * @param questionVersionId  the pinned question version (PRD SNP-2)
     * @param optionOrder        stable option IDs in display order for MCQ; empty for other types
     */
    public record Item(String itemKey, UUID paperItemId, UUID questionVersionId, QuestionType type,
                       ScoringRuleDto rule, List<String> optionOrder) {
        public Item {
            optionOrder = List.copyOf(optionOrder);
        }
    }
}
