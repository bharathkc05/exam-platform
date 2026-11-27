package com.examplatform.delivery.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.delivery.domain.exam.LiveCoveragePolicy.Assignment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LiveCoveragePolicyTest {

    private static final UUID P1 = UUID.randomUUID();
    private static final UUID P2 = UUID.randomUUID();

    private static List<Assignment> explicit(UUID proctor, int candidates) {
        return IntStream.range(0, candidates).mapToObj(i -> new Assignment(proctor, UUID.randomUUID())).toList();
    }

    @Test
    @DisplayName("LIV-2: a proctor may watch up to 50 candidates; the 51st is refused")
    void hardCap() {
        assertThat(LiveCoveragePolicy.overHardCap(explicit(P1, 50), 300)).isEmpty();
        assertThat(LiveCoveragePolicy.overHardCap(explicit(P1, 51), 300)).containsEntry(P1, 51).hasSize(1);
    }

    @Test
    @DisplayName("LIV-2: a whole-exam assignment covers every candidate of the exam")
    void wholeExam() {
        List<Assignment> rows = new ArrayList<>(explicit(P2, 10));
        rows.add(new Assignment(P1, null));
        assertThat(LiveCoveragePolicy.coverage(rows, 40)).containsEntry(P1, 40).containsEntry(P2, 10);
        assertThat(LiveCoveragePolicy.overHardCap(rows, 51)).containsOnlyKeys(P1);
    }

    @Test
    @DisplayName("LIV-2: duplicate rows for the same candidate are counted once")
    void duplicates() {
        UUID candidate = UUID.randomUUID();
        assertThat(LiveCoveragePolicy.coverage(List.of(new Assignment(P1, candidate), new Assignment(P1, candidate)), 5))
                .containsEntry(P1, 1);
    }
}
