package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Publish-readiness of a paper against the question data (PRD PAP-2, EXM-4, SNP-1, F2):
 * FIXED items must reference PUBLISHED versions of P1 types, no question (lineage) may be fixed twice, every pool
 * must have at least N candidates outside the fixed questions, and all pools together must be fillable without
 * repeating a question.
 */
public final class PaperChecks {

    private PaperChecks() {
    }

    /**
     * @param fixedRefs      every referenced FIXED version that exists, by version ID
     * @param poolCandidates for each POOL item ID, its eligible current published questions
     */
    public static PaperValidation validate(ExamPaper paper, Map<UUID, QuestionRef> fixedRefs,
                                           Map<UUID, List<QuestionRef>> poolCandidates) {
        List<PaperValidation.Problem> problems = new ArrayList<>();
        Map<UUID, int[]> fixedLineages = new HashMap<>();

        for (ExamSection section : paper.sections()) {
            for (PaperItem item : section.items()) {
                if (item.selection() instanceof ItemSelection.Fixed fixed) {
                    QuestionRef ref = fixedRefs.get(fixed.questionId());
                    if (ref == null) {
                        problems.add(problem(section, item, "Question version " + fixed.questionId() + " does not exist"));
                    } else if (ref.status() != QuestionStatus.PUBLISHED) {
                        problems.add(problem(section, item, "Question version must be PUBLISHED (is " + ref.status() + ")"));
                    } else if (ref.type() == QuestionType.CODE) {
                        problems.add(problem(section, item, "CODE questions are not available before phase P3"));
                    } else {
                        int[] first = fixedLineages.putIfAbsent(ref.lineageId(), new int[] {section.ordinal(), item.ordinal()});
                        if (first != null) {
                            problems.add(problem(section, item, "The same question is already fixed at section "
                                    + first[0] + ", item " + first[1]));
                        }
                    }
                }
            }
        }

        List<List<QuestionRef>> slots = new ArrayList<>();
        for (ExamSection section : paper.sections()) {
            for (PaperItem item : section.items()) {
                if (item.selection() instanceof ItemSelection.Pool pool) {
                    List<QuestionRef> eligible = poolCandidates.getOrDefault(item.id(), List.of()).stream()
                            .filter(ref -> !fixedLineages.containsKey(ref.lineageId()))
                            .toList();
                    if (eligible.size() < pool.count()) {
                        problems.add(problem(section, item, "Pool has " + eligible.size()
                                + " matching published questions (excluding fixed ones) but needs " + pool.count()));
                    }
                    for (int k = 0; k < pool.count(); k++) {
                        slots.add(eligible);
                    }
                }
            }
        }
        boolean perPoolOk = problems.stream().noneMatch(p -> p.message().startsWith("Pool has"));
        if (perPoolOk && !slots.isEmpty()
                && PoolAssignment.solve(slots, new HashSet<>(fixedLineages.keySet())).isEmpty()) {
            problems.add(new PaperValidation.Problem(null, null,
                    "Pools overlap: there are not enough distinct questions to fill every pool without repeating one"));
        }
        return new PaperValidation(problems);
    }

    /** Distinct lineages used by FIXED items, given their refs. */
    static Set<UUID> fixedLineages(ExamPaper paper, Map<UUID, QuestionRef> fixedRefs) {
        Set<UUID> lineages = new HashSet<>();
        for (ExamSection section : paper.sections()) {
            for (PaperItem item : section.items()) {
                if (item.selection() instanceof ItemSelection.Fixed fixed && fixedRefs.containsKey(fixed.questionId())) {
                    lineages.add(fixedRefs.get(fixed.questionId()).lineageId());
                }
            }
        }
        return lineages;
    }

    private static PaperValidation.Problem problem(ExamSection section, PaperItem item, String message) {
        return new PaperValidation.Problem(section.ordinal(), item.ordinal(), message);
    }
}
