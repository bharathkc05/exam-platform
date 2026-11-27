package com.examplatform.delivery.domain.exam;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * PRD LIV-2: how many candidates each proctor watches live. Up to {@link #RECOMMENDED} is comfortable, the UI warns
 * above it, and {@link #HARD_CAP} is refused. A whole-exam assignment covers every candidate.
 */
public final class LiveCoveragePolicy {

    public static final int RECOMMENDED = 30;
    public static final int HARD_CAP = 50;

    private LiveCoveragePolicy() {
    }

    /** One assignment row; {@code candidateId == null} assigns the whole exam. */
    public record Assignment(UUID proctorId, UUID candidateId) {
    }

    /** @return the number of distinct candidates each proctor covers */
    public static Map<UUID, Integer> coverage(Collection<Assignment> assignments, int candidateCount) {
        Map<UUID, Set<UUID>> explicit = new HashMap<>();
        Set<UUID> wholeExam = new HashSet<>();
        for (Assignment a : assignments) {
            if (a.candidateId() == null) {
                wholeExam.add(a.proctorId());
            } else {
                explicit.computeIfAbsent(a.proctorId(), k -> new HashSet<>()).add(a.candidateId());
            }
        }
        Map<UUID, Integer> result = new HashMap<>();
        explicit.forEach((proctor, candidates) -> result.put(proctor, candidates.size()));
        wholeExam.forEach(proctor -> result.put(proctor, candidateCount));
        return result;
    }

    /** @return proctors above the hard cap with their coverage, empty when the assignment is acceptable */
    public static Map<UUID, Integer> overHardCap(Collection<Assignment> assignments, int candidateCount) {
        return coverage(assignments, candidateCount).entrySet().stream()
                .filter(e -> e.getValue() > HARD_CAP)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
