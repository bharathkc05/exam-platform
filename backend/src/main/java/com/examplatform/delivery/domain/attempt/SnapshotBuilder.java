package com.examplatform.delivery.domain.attempt;

import com.examplatform.assessment.api.ResolvedPaper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * Builds a {@link SnapshotContent} from a resolved paper (PRD SNP-4): every MCQ option gets a random per-attempt
 * opaque ID, so a candidate's client never sees stable option IDs and cannot correlate options across attempts.
 * Pure; the caller supplies a cryptographically strong random generator.
 */
public final class SnapshotBuilder {

    private static final char[] ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789".toCharArray();
    private static final int OPAQUE_LENGTH = 10;

    private SnapshotBuilder() {
    }

    public static SnapshotContent build(ResolvedPaper resolved, RandomGenerator random) {
        Set<String> used = new HashSet<>();
        List<SnapshotContent.Section> sections = new ArrayList<>();
        for (ResolvedPaper.Section section : resolved.sections()) {
            List<SnapshotContent.Item> items = new ArrayList<>();
            for (ResolvedPaper.Item item : section.items()) {
                List<String> order = new ArrayList<>();
                Map<String, String> opaqueToStable = new LinkedHashMap<>();
                for (String stable : item.optionOrder()) {
                    String opaque = opaqueId(random, used);
                    order.add(opaque);
                    opaqueToStable.put(opaque, stable);
                }
                items.add(new SnapshotContent.Item(item.itemKey(), item.paperItemId(), item.questionVersionId(),
                        item.type(), item.rule(), order, opaqueToStable));
            }
            sections.add(new SnapshotContent.Section(section.ordinal(), section.title(), section.instructions(),
                    section.durationSeconds(), items));
        }
        return new SnapshotContent(resolved.paperId(), sections);
    }

    private static String opaqueId(RandomGenerator random, Set<String> used) {
        while (true) {
            char[] id = new char[OPAQUE_LENGTH];
            for (int i = 0; i < OPAQUE_LENGTH; i++) {
                id[i] = ALPHABET[random.nextInt(ALPHABET.length)];
            }
            String candidate = new String(id);
            if (used.add(candidate)) {
                return candidate;
            }
        }
    }
}
