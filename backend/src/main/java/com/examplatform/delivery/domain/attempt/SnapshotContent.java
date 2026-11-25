package com.examplatform.delivery.domain.attempt;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.ScoringRuleDto;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The frozen, per-attempt paper stored in {@code delivery.paper_snapshots.content} and cached as
 * {@code snap:{attemptId}} (PRD SNP-1, SNP-2, SNP-4; ARCHITECTURE §3.3). Pins question versions, order and the
 * option permutation; holds no question content and no answer keys.
 */
public record SnapshotContent(UUID paperId, List<Section> sections) {

    public SnapshotContent {
        sections = List.copyOf(sections);
    }

    public record Section(int ordinal, String title, String instructions, Integer durationSeconds, List<Item> items) {
        public Section {
            items = List.copyOf(items);
        }
    }

    /**
     * @param optionOrder    per-attempt opaque option IDs in display order (MCQ only)
     * @param opaqueToStable maps each opaque ID back to the stable option ID, for grading; never sent to clients
     */
    public record Item(String itemKey, UUID paperItemId, UUID questionVersionId, QuestionType type,
                       ScoringRuleDto rule, List<String> optionOrder, Map<String, String> opaqueToStable) {
        public Item {
            optionOrder = List.copyOf(optionOrder);
            opaqueToStable = Map.copyOf(opaqueToStable);
        }
    }

    public Optional<Item> item(String itemKey) {
        return sections.stream().flatMap(s -> s.items().stream()).filter(i -> i.itemKey().equals(itemKey)).findFirst();
    }

    public int itemCount() {
        return sections.stream().mapToInt(s -> s.items().size()).sum();
    }

    public List<UUID> questionVersionIds() {
        return sections.stream().flatMap(s -> s.items().stream()).map(Item::questionVersionId).distinct().toList();
    }
}
