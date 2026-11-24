package com.examplatform.assessment.domain.paper;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Assigns one question to every pool slot so that no lineage is used twice in an attempt (PRD SNP-1: "even across
 * pools"). Solved as bipartite matching with augmenting paths (Kuhn's algorithm), which succeeds whenever any
 * valid assignment exists, unlike greedy sampling when pools overlap. Deterministic: slots are processed in order
 * and candidates in the order given, so a seeded shuffle of candidates yields a reproducible, random-looking
 * result.
 */
public final class PoolAssignment {

    private final List<List<QuestionRef>> candidates;
    private final Set<UUID> excludedLineages;
    private final QuestionRef[] assigned;
    private final Map<UUID, Integer> slotOfLineage = new HashMap<>();

    private PoolAssignment(List<List<QuestionRef>> candidates, Set<UUID> excludedLineages) {
        this.candidates = candidates;
        this.excludedLineages = excludedLineages;
        this.assigned = new QuestionRef[candidates.size()];
    }

    /**
     * @param slotCandidates   for each slot, the eligible questions in preference order
     * @param excludedLineages lineages already used by FIXED items
     * @return the question for each slot, or empty if the slots cannot all be filled without repeats
     */
    public static Optional<List<QuestionRef>> solve(List<List<QuestionRef>> slotCandidates, Set<UUID> excludedLineages) {
        PoolAssignment assignment = new PoolAssignment(slotCandidates, excludedLineages);
        for (int slot = 0; slot < slotCandidates.size(); slot++) {
            if (!assignment.augment(slot, new HashSet<>())) {
                return Optional.empty();
            }
        }
        return Optional.of(List.of(assignment.assigned));
    }

    private boolean augment(int slot, Set<UUID> visited) {
        for (QuestionRef candidate : candidates.get(slot)) {
            UUID lineage = candidate.lineageId();
            if (excludedLineages.contains(lineage) || !visited.add(lineage)) {
                continue;
            }
            Integer holder = slotOfLineage.get(lineage);
            if (holder == null || augment(holder, visited)) {
                slotOfLineage.put(lineage, slot);
                assigned[slot] = candidate;
                return true;
            }
        }
        return false;
    }
}
