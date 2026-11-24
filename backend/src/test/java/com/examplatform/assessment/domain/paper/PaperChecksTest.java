package com.examplatform.assessment.domain.paper;

import static com.examplatform.assessment.domain.paper.PaperFixtures.fixed;
import static com.examplatform.assessment.domain.paper.PaperFixtures.items;
import static com.examplatform.assessment.domain.paper.PaperFixtures.mcq;
import static com.examplatform.assessment.domain.paper.PaperFixtures.mcqs;
import static com.examplatform.assessment.domain.paper.PaperFixtures.paper;
import static com.examplatform.assessment.domain.paper.PaperFixtures.pool;
import static com.examplatform.assessment.domain.paper.PaperFixtures.section;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaperChecksTest {

    private final UUID bank = UUID.randomUUID();

    @Test
    @DisplayName("PAP-2 / EXM-4: FIXED items must reference existing PUBLISHED versions, each question once")
    void fixedReferences() {
        QuestionRef published = mcq(4);
        QuestionRef draft = new QuestionRef(UUID.randomUUID(), UUID.randomUUID(), QuestionType.MCQ_SINGLE,
                QuestionStatus.DRAFT, List.of("a", "b"));
        QuestionRef otherVersionSameLineage = new QuestionRef(UUID.randomUUID(), published.lineageId(),
                QuestionType.MCQ_SINGLE, QuestionStatus.PUBLISHED, List.of("a", "b"));
        QuestionRef missing = mcq(4);
        ExamPaper paper = paper(section("S", false, fixed(published), fixed(draft), fixed(otherVersionSameLineage),
                fixed(missing)));

        PaperValidation validation = PaperChecks.validate(paper, Map.of(published.versionId(), published,
                draft.versionId(), draft, otherVersionSameLineage.versionId(), otherVersionSameLineage), Map.of());

        assertThat(validation.problems()).extracting(PaperValidation.Problem::itemOrdinal).containsExactly(2, 3, 4);
        assertThat(validation.problems().get(1).message()).contains("already fixed at section 1, item 1");
    }

    @Test
    @DisplayName("PAP-2: a pool needs at least N candidates outside the fixed questions")
    void poolSufficiency() {
        QuestionRef shared = mcq(4);
        ExamPaper paper = paper(section("S", false, fixed(shared), pool(bank, 3)));
        List<QuestionRef> candidates = List.of(shared, mcq(4), mcq(4));

        PaperValidation validation = PaperChecks.validate(paper, Map.of(shared.versionId(), shared),
                Map.of(items(paper).get(1).id(), candidates));

        assertThat(validation.valid()).isFalse();
        assertThat(validation.problems().getFirst().message()).contains("has 2 matching", "needs 3");
    }

    @Test
    @DisplayName("SNP-1: overlapping pools that are individually sufficient but jointly impossible are rejected")
    void jointInfeasibility() {
        List<QuestionRef> sharedThree = mcqs(3);
        ExamPaper paper = paper(section("S", false, pool(bank, 2), pool(bank, 2)));
        List<PaperItem> all = items(paper);

        PaperValidation validation = PaperChecks.validate(paper, Map.of(),
                Map.of(all.get(0).id(), sharedThree, all.get(1).id(), sharedThree));

        assertThat(validation.problems()).singleElement()
                .satisfies(p -> assertThat(p.message()).contains("Pools overlap"));
    }

    @Test
    @DisplayName("SNP-1: matching finds an assignment that greedy first-choice sampling would miss")
    void matchingBeatsGreedy() {
        QuestionRef a = mcq(2);
        QuestionRef b = mcq(2);
        // Slot 0 prefers a but could take b; slot 1 can only take a.
        assertThat(PoolAssignment.solve(List.of(List.of(a, b), List.of(a)), java.util.Set.of()))
                .hasValueSatisfying(assigned -> assertThat(assigned).containsExactly(b, a));
    }

    @Test
    @DisplayName("PAP-1/PAP-3: structure rules — 1-10 sections, non-empty sections, 0 <= negative <= marks")
    void structureRules() {
        assertThatThrownBy(() -> ExamPaper.create(UUID.randomUUID(), UUID.randomUUID(),
                new PaperSpec("P", List.of()), UUID::randomUUID, PaperFixtures.NOW))
                .isInstanceOf(AssessmentRuleViolation.class);
        assertThatThrownBy(() -> paper(section("S", false)))
                .isInstanceOf(AssessmentRuleViolation.class);
        assertThatThrownBy(() -> paper(section("S", false, new PaperSpec.ItemSpec(
                new ItemSelection.Fixed(UUID.randomUUID()), new BigDecimal("1"), new BigDecimal("2"), null, true))))
                .isInstanceOf(AssessmentRuleViolation.class);
    }

    @Test
    @DisplayName("PAP-1: restructuring keeps row IDs by position; a frozen paper cannot change (EXM-4)")
    void restructureAndFreeze() {
        ExamPaper paper = paper(section("A", false, pool(bank, 1), pool(bank, 2)), section("B", false, pool(bank, 1)));
        UUID firstItem = items(paper).getFirst().id();
        UUID firstSection = paper.sections().getFirst().id();

        paper.restructure(new PaperSpec("Renamed", List.of(section("A2", true, pool(bank, 3)))), UUID::randomUUID);

        assertThat(paper.sections()).hasSize(1);
        assertThat(paper.sections().getFirst().id()).isEqualTo(firstSection);
        assertThat(items(paper)).singleElement().satisfies(i -> assertThat(i.id()).isEqualTo(firstItem));
        assertThat(paper.itemCount()).isEqualTo(3);
        assertThat(paper.totalMarks()).isEqualByComparingTo("3");

        paper.freeze(PaperFixtures.NOW);
        assertThatThrownBy(() -> paper.restructure(new PaperSpec("x", List.of(section("A", false, pool(bank, 1)))),
                UUID::randomUUID)).isInstanceOf(AssessmentRuleViolation.class);
    }
}
