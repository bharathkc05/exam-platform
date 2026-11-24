package com.examplatform.assessment;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperStatus;
import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.ItemSelection;
import com.examplatform.assessment.domain.paper.PaperSpec;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.Question;
import com.examplatform.assessment.domain.question.QuestionBank;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import com.examplatform.assessment.persistence.PaperRepository;
import com.examplatform.assessment.persistence.QuestionBankRepository;
import com.examplatform.assessment.persistence.QuestionRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.InfrastructureContainers;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.transaction.support.TransactionTemplate;

/** Boots only assessment + shared (CLAUDE.md §7) and exercises the facades delivery depends on. */
@ApplicationModuleTest(mode = ApplicationModuleTest.BootstrapMode.DIRECT_DEPENDENCIES)
class AssessmentModuleTest extends InfrastructureContainers {

    @Autowired PaperFacade papers;
    @Autowired QuestionContentFacade content;
    @Autowired QuestionBankRepository banks;
    @Autowired QuestionRepository questions;
    @Autowired PaperRepository paperRepository;
    @Autowired ValidatorRegistry validators;
    @Autowired TransactionTemplate tx;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;

    @Test
    @DisplayName("EXM-4 / SNP-2: a paper freezes and resolves to pinned, published, student-viewable versions")
    void freezeResolveView() {
        UUID owner = ids.next();
        UUID bankId = ids.next();
        List<UUID> questionIds = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            banks.save(new QuestionBank(bankId, "Module bank", null, owner, clock.instant()));
            for (int i = 0; i < 4; i++) {
                Question q = Question.newDraft(ids.next(), bankId, new QuestionContent("Q" + i, Difficulty.EASY,
                        List.of("m"), BigDecimal.ONE, new McqPayload(SelectionMode.SINGLE, List.of(
                        new McqPayload.McqOption("a", "A", true), new McqPayload.McqOption("b", "B", false)))),
                        owner, clock.instant());
                q.publish(validators, clock.instant());
                questions.save(q);
                questionIds.add(q.id());
            }
        });
        UUID paperId = ids.next();
        tx.executeWithoutResult(s -> paperRepository.save(ExamPaper.create(paperId, owner, new PaperSpec("Module paper",
                List.of(new PaperSpec.SectionSpec("S", null, null, true, List.of(new PaperSpec.ItemSpec(
                        new ItemSelection.Pool(bankId, List.of("m"), null, 3), BigDecimal.ONE, BigDecimal.ZERO,
                        null, true))))), ids::next, clock.instant())));

        assertThat(papers.freeze(paperId).status()).isEqualTo(PaperStatus.FROZEN);
        ResolvedPaper resolved = papers.resolveForAttempt(paperId, 99L);
        List<UUID> drawn = resolved.sections().getFirst().items().stream()
                .map(ResolvedPaper.Item::questionVersionId).toList();

        assertThat(drawn).hasSize(3).doesNotHaveDuplicates();
        assertThat(questionIds).containsAll(drawn);
        assertThat(content.studentViews(drawn)).hasSize(3)
                .allSatisfy(v -> assertThat(v.options()).extracting(o -> o.id()).containsExactlyInAnyOrder("a", "b"));
    }
}
