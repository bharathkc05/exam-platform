package com.examplatform.assessment.domain.paper;

import static com.examplatform.assessment.domain.paper.PaperFixtures.fixed;
import static com.examplatform.assessment.domain.paper.PaperFixtures.items;
import static com.examplatform.assessment.domain.paper.PaperFixtures.mcq;
import static com.examplatform.assessment.domain.paper.PaperFixtures.mcqs;
import static com.examplatform.assessment.domain.paper.PaperFixtures.paper;
import static com.examplatform.assessment.domain.paper.PaperFixtures.pool;
import static com.examplatform.assessment.domain.paper.PaperFixtures.section;
import static com.examplatform.assessment.domain.paper.PaperFixtures.trueFalse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.assessment.api.ResolvedPaper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CLAUDE.md §7: PaperResolver determinism and the SNP-1 invariants, over many seeds. */
class PaperResolverTest {

    private final UUID bank = UUID.randomUUID();
    private QuestionRef fixedMcq;
    private QuestionRef fixedTf;
    private List<QuestionRef> poolA;
    private List<QuestionRef> poolB;
    private ExamPaper paper;
    private Map<UUID, QuestionRef> fixedRefs;
    private Map<UUID, List<QuestionRef>> members;

    @BeforeEach
    void setUp() {
        fixedMcq = mcq(5);
        fixedTf = trueFalse();
        poolA = mcqs(8);
        // Pool B overlaps pool A heavily and also contains the fixed question's lineage.
        poolB = new ArrayList<>(poolA.subList(0, 5));
        poolB.add(fixedMcq);
        poolB.addAll(mcqs(1));
        paper = paper(
                section("Fixed", false, fixed(fixedMcq), fixed(fixedTf)),
                section("Pools", true, pool(bank, 4), pool(bank, 3)));
        fixedRefs = Map.of(fixedMcq.versionId(), fixedMcq, fixedTf.versionId(), fixedTf);
        List<PaperItem> all = items(paper);
        members = Map.of(all.get(2).id(), poolA, all.get(3).id(), poolB);
    }

    @Test
    @DisplayName("SNP-1/SNP-2 + P1-AC2: the same seed always reproduces the same paper")
    void deterministic() {
        for (long seed = 0; seed < 50; seed++) {
            assertThat(PaperResolver.resolve(paper, fixedRefs, members, seed))
                    .isEqualTo(PaperResolver.resolve(paper, fixedRefs, members, seed));
        }
    }

    @Test
    @DisplayName("P1-AC2: different seeds produce different item and option orders")
    void seedsDiffer() {
        Set<List<UUID>> orders = new HashSet<>();
        for (long seed = 0; seed < 20; seed++) {
            orders.add(questionIds(PaperResolver.resolve(paper, fixedRefs, members, seed)));
        }
        assertThat(orders).hasSizeGreaterThan(10);
    }

    @Test
    @DisplayName("SNP-1 + P1-AC1: no question appears twice, even across overlapping pools and fixed items")
    void noRepeatsAcrossPools() {
        for (long seed = 0; seed < 300; seed++) {
            List<UUID> ids = questionIds(PaperResolver.resolve(paper, fixedRefs, members, seed));
            assertThat(ids).as("seed %d", seed).hasSize(9).doesNotHaveDuplicates();
            assertThat(ids.stream().filter(id -> id.equals(fixedMcq.versionId())).count()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("PAP-1: item shuffling stays within a section; sections keep their order")
    void sectionsKeepOrder() {
        ResolvedPaper resolved = PaperResolver.resolve(paper, fixedRefs, members, 7);
        assertThat(resolved.sections()).extracting(ResolvedPaper.Section::title).containsExactly("Fixed", "Pools");
        assertThat(resolved.sections().getFirst().items()).extracting(ResolvedPaper.Item::questionVersionId)
                .containsExactly(fixedMcq.versionId(), fixedTf.versionId());
        assertThat(resolved.sections().get(1).items()).hasSize(7);
    }

    @Test
    @DisplayName("PAP-4: TRUE_FALSE has no option order; MCQ options are a permutation of the stable IDs")
    void optionPermutation() {
        Set<List<String>> seen = new HashSet<>();
        for (long seed = 0; seed < 30; seed++) {
            ResolvedPaper resolved = PaperResolver.resolve(paper, fixedRefs, members, seed);
            ResolvedPaper.Item mcqItem = resolved.sections().getFirst().items().get(0);
            ResolvedPaper.Item tfItem = resolved.sections().getFirst().items().get(1);
            assertThat(mcqItem.optionOrder()).containsExactlyInAnyOrderElementsOf(fixedMcq.optionIds());
            assertThat(tfItem.optionOrder()).isEmpty();
            seen.add(mcqItem.optionOrder());
        }
        assertThat(seen).hasSizeGreaterThan(1);
    }

    @Test
    @DisplayName("PAP-4: shuffleOptions=false keeps the authored option order")
    void noShuffleWhenDisabled() {
        QuestionRef ref = mcq(6);
        ExamPaper unshuffled = paper(section("S", false, new PaperSpec.ItemSpec(new ItemSelection.Fixed(ref.versionId()),
                BigDecimal.ONE, BigDecimal.ZERO, null, false)));
        for (long seed = 0; seed < 10; seed++) {
            ResolvedPaper resolved = PaperResolver.resolve(unshuffled, Map.of(ref.versionId(), ref), Map.of(), seed);
            assertThat(resolved.sections().getFirst().items().getFirst().optionOrder()).isEqualTo(ref.optionIds());
        }
    }

    @Test
    @DisplayName("SNP-1: item keys are stable per slot and the scoring rule is carried through")
    void itemKeysAndRules() {
        ResolvedPaper resolved = PaperResolver.resolve(paper, fixedRefs, members, 3);
        List<PaperItem> all = items(paper);
        Set<String> keys = resolved.sections().stream().flatMap(s -> s.items().stream())
                .map(ResolvedPaper.Item::itemKey).collect(Collectors.toSet());
        assertThat(keys).contains(all.get(0).id() + "-0", all.get(2).id() + "-3", all.get(3).id() + "-2").hasSize(9);
        ResolvedPaper.Item poolItem = resolved.sections().get(1).items().getFirst();
        assertThat(poolItem.rule().negativeMarks()).isEqualByComparingTo("0.25");
    }

    @Test
    @DisplayName("F2: frozen pools that cannot fill the paper fail loudly")
    void exhaustedPoolsFail() {
        Map<UUID, List<QuestionRef>> tooSmall = new HashMap<>(members);
        tooSmall.put(items(paper).get(3).id(), List.of(poolA.getFirst()));
        assertThatThrownBy(() -> PaperResolver.resolve(paper, fixedRefs, tooSmall, 1))
                .isInstanceOf(PoolExhaustedException.class);
    }

    private static List<UUID> questionIds(ResolvedPaper resolved) {
        return resolved.sections().stream().flatMap(s -> s.items().stream())
                .map(ResolvedPaper.Item::questionVersionId).toList();
    }
}
