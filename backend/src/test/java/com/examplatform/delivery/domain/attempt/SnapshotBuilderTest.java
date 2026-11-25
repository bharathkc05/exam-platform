package com.examplatform.delivery.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.assessment.api.ScoringRuleDto;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SnapshotBuilderTest {

    private static final ScoringRuleDto RULE = new ScoringRuleDto(BigDecimal.ONE, BigDecimal.ZERO, null);

    private static ResolvedPaper paper() {
        UUID item = UUID.randomUUID();
        return new ResolvedPaper(UUID.randomUUID(), 7L, List.of(new ResolvedPaper.Section(1, "S", null, 600, List.of(
                new ResolvedPaper.Item(item + "-0", item, UUID.randomUUID(), QuestionType.MCQ_SINGLE, RULE,
                        List.of("c", "a", "d", "b")),
                new ResolvedPaper.Item(item + "-1", item, UUID.randomUUID(), QuestionType.TRUE_FALSE, RULE, List.of()),
                new ResolvedPaper.Item(item + "-2", item, UUID.randomUUID(), QuestionType.MCQ_MULTI, RULE,
                        List.of("x", "y"))))));
    }

    @Test
    @DisplayName("SNP-4: options get per-attempt opaque IDs that map back to the stable IDs in display order")
    void opaqueIds() {
        ResolvedPaper resolved = paper();
        SnapshotContent snapshot = SnapshotBuilder.build(resolved, new SplittableRandom(1));

        SnapshotContent.Item mcq = snapshot.sections().getFirst().items().getFirst();
        assertThat(mcq.optionOrder()).hasSize(4).doesNotContain("a", "b", "c", "d");
        assertThat(mcq.optionOrder().stream().map(mcq.opaqueToStable()::get).toList())
                .containsExactly("c", "a", "d", "b");
        assertThat(snapshot.sections().getFirst().items().get(1).optionOrder()).isEmpty();
        assertThat(snapshot.itemCount()).isEqualTo(3);
        assertThat(snapshot.item(mcq.itemKey())).contains(mcq);
    }

    @Test
    @DisplayName("SNP-4: opaque IDs are unique within an attempt and differ between attempts")
    void uniqueness() {
        ResolvedPaper resolved = paper();
        SnapshotContent first = SnapshotBuilder.build(resolved, new SplittableRandom(1));
        SnapshotContent second = SnapshotBuilder.build(resolved, new SplittableRandom(2));
        Set<String> ids = new HashSet<>();
        first.sections().getFirst().items().forEach(i -> ids.addAll(i.optionOrder()));
        assertThat(ids).hasSize(6);
        assertThat(second.sections().getFirst().items().getFirst().optionOrder())
                .isNotEqualTo(first.sections().getFirst().items().getFirst().optionOrder());
    }
}
