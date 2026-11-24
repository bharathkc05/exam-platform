package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.ResolvedPaper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a frozen paper and a seed into one attempt's concrete paper (PRD SNP-1, SNP-2, PAP-4; ARCHITECTURE §3.3).
 *
 * <p>Deterministic by construction: a single {@link Random} seeded with the attempt seed (its algorithm is fixed
 * by the Java specification) is consumed in a fixed order: pool candidate shuffles, then item shuffles, then
 * option permutations. The same seed therefore reproduces the same paper for disputes and reloads. Pool slots are
 * filled by {@link PoolAssignment}, so no question appears twice even across pools. TRUE_FALSE and FILL_BLANK
 * have no option permutation; MCQ options are permuted only when the item allows it.
 */
public final class PaperResolver {

    private PaperResolver() {
    }

    /**
     * @param fixedRefs   the FIXED versions, by version ID
     * @param poolMembers the frozen candidate set of each POOL item, by paper item ID (AD-14)
     * @throws PoolExhaustedException if the frozen pools cannot fill the paper (PRD F2: must fail loudly)
     */
    public static ResolvedPaper resolve(ExamPaper paper, Map<UUID, QuestionRef> fixedRefs,
                                        Map<UUID, List<QuestionRef>> poolMembers, long seed) {
        Random random = new Random(seed);
        Set<UUID> fixedLineages = PaperChecks.fixedLineages(paper, fixedRefs);

        // 1. Seeded preference order of each pool, then a repeat-free assignment of all pool slots.
        List<List<QuestionRef>> slots = new ArrayList<>();
        for (ExamSection section : paper.sections()) {
            for (PaperItem item : section.items()) {
                if (item.selection() instanceof ItemSelection.Pool pool) {
                    List<QuestionRef> shuffled = new ArrayList<>(poolMembers.getOrDefault(item.id(), List.of()));
                    Collections.shuffle(shuffled, random);
                    for (int k = 0; k < pool.count(); k++) {
                        slots.add(shuffled);
                    }
                }
            }
        }
        List<QuestionRef> assigned = PoolAssignment.solve(slots, fixedLineages)
                .orElseThrow(() -> new PoolExhaustedException(paper.id()));

        // 2. Items per section in authored order, then the optional seeded item shuffle.
        int slot = 0;
        List<List<Draft>> sectionItems = new ArrayList<>();
        for (ExamSection section : paper.sections()) {
            List<Draft> items = new ArrayList<>();
            for (PaperItem item : section.items()) {
                switch (item.selection()) {
                    case ItemSelection.Fixed fixed -> {
                        QuestionRef ref = fixedRefs.get(fixed.questionId());
                        if (ref == null) {
                            throw new IllegalStateException("fixed question " + fixed.questionId() + " is missing");
                        }
                        items.add(new Draft(item, 0, ref));
                    }
                    case ItemSelection.Pool pool -> {
                        for (int k = 0; k < pool.count(); k++) {
                            items.add(new Draft(item, k, assigned.get(slot++)));
                        }
                    }
                }
            }
            if (section.shuffleItems()) {
                Collections.shuffle(items, random);
            }
            sectionItems.add(items);
        }

        // 3. Option permutations, in final display order.
        List<ResolvedPaper.Section> sections = new ArrayList<>();
        List<ExamSection> paperSections = paper.sections();
        for (int s = 0; s < paperSections.size(); s++) {
            ExamSection section = paperSections.get(s);
            List<ResolvedPaper.Item> items = new ArrayList<>();
            for (Draft draft : sectionItems.get(s)) {
                List<String> optionOrder = List.of();
                if (draft.ref().isMcq()) {
                    List<String> options = new ArrayList<>(draft.ref().optionIds());
                    if (draft.item().shuffleOptions()) {
                        Collections.shuffle(options, random);
                    }
                    optionOrder = options;
                }
                items.add(new ResolvedPaper.Item(draft.item().id() + "-" + draft.k(), draft.item().id(),
                        draft.ref().versionId(), draft.ref().type(), draft.item().rule(), optionOrder));
            }
            sections.add(new ResolvedPaper.Section(section.ordinal(), section.title(), section.instructions(),
                    section.durationSeconds(), items));
        }
        return new ResolvedPaper(paper.id(), seed, sections);
    }

    private record Draft(PaperItem item, int k, QuestionRef ref) {
    }
}
