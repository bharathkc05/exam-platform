package com.examplatform.assessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperNotPublishableException;
import com.examplatform.assessment.api.PaperStatus;
import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.shared.security.Role;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD PAP-1..4, EXM-4, SNP-1/2, QB-6 and AD-14. */
class PaperFlowIT extends AssessmentItSupport {

    @Autowired PaperFacade paperFacade;
    @Autowired QuestionContentFacade content;

    private Map<String, Object> paperBody(UUID fixedTf, UUID bank, int poolCount) {
        return Map.of("title", "Midterm", "sections", List.of(
                Map.of("title", "Warm-up", "shuffleItems", false, "items", List.of(
                        Map.of("selection", Map.of("kind", "FIXED", "questionId", fixedTf), "marks", 1))),
                Map.of("title", "Algebra", "shuffleItems", true, "durationSeconds", 600, "items", List.of(
                        Map.of("selection", Map.of("kind", "POOL", "bankId", bank, "tagsAll", List.of("Algebra"),
                                "count", poolCount), "marks", 2, "negativeMarks", 0.5)))));
    }

    @Test
    @DisplayName("PAP-2: pool sufficiency and FIXED references are checked when the paper is saved")
    void validationAtSave() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID tf = createPublished(examiner, bank, trueFalse("Is 1 odd?"));
        for (int i = 0; i < 3; i++) {
            createPublished(examiner, bank, mcq("Solve " + i, List.of("algebra"), "x", "y"));
        }
        UUID draftTf = UUID.fromString(createDraft(examiner, bank, trueFalse("draft")).get("id").asString());

        api.postJson("/api/papers", paperBody(tf, bank, 4), examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("sections[1].items[0]"));
        api.postJson("/api/papers", paperBody(draftTf, bank, 3), examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("sections[0].items[0]"));

        JsonNode paper = read(api.postJson("/api/papers", paperBody(tf, bank, 3), examiner.session())
                .andExpect(status().isCreated()));
        assertThat(paper.get("itemCount").asInt()).isEqualTo(4);
        assertThat(paper.get("totalMarks").decimalValue()).isEqualByComparingTo("7");
        api.post("/api/papers/" + paper.get("id").asString() + "/validate", examiner.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.problems.length()").value(0));
        api.get("/api/papers/" + paper.get("id").asString(), user(Role.EXAMINER).session())
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("EXM-4 / AD-14: freezing materializes pools; later questions never enter; the paper is immutable")
    void freezeAndResolve() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID tf = createPublished(examiner, bank, trueFalse("Is 2 even?"));
        Set<UUID> poolQuestions = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            poolQuestions.add(createPublished(examiner, bank, mcq("Factor " + i, List.of("algebra"), "a", "b", "c")));
        }
        UUID paperId = UUID.fromString(read(api.postJson("/api/papers", paperBody(tf, bank, 3), examiner.session())
                .andExpect(status().isCreated())).get("id").asString());

        assertThat(paperFacade.freeze(paperId).status()).isEqualTo(PaperStatus.FROZEN);
        assertThat(paperFacade.freeze(paperId).status()).as("idempotent").isEqualTo(PaperStatus.FROZEN);
        UUID late = createPublished(examiner, bank, mcq("Late arrival", List.of("algebra"), "a", "b"));

        api.putJson("/api/papers/" + paperId, paperBody(tf, bank, 2), examiner.session())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAPER_FROZEN"));

        for (long seed = 0; seed < 40; seed++) {
            ResolvedPaper resolved = paperFacade.resolveForAttempt(paperId, seed);
            List<UUID> questions = resolved.sections().stream().flatMap(s -> s.items().stream())
                    .map(ResolvedPaper.Item::questionVersionId).toList();
            assertThat(questions).hasSize(4).doesNotHaveDuplicates().doesNotContain(late);
            assertThat(questions.get(0)).isEqualTo(tf);
            assertThat(poolQuestions).containsAll(questions.subList(1, 4));
            assertThat(resolved).isEqualTo(paperFacade.resolveForAttempt(paperId, seed));
        }
        assertThat(paperFacade.validateForPublish(paperId).valid()).isTrue();
    }

    @Test
    @DisplayName("EXM-4: a paper whose fixed question was archived cannot be frozen")
    void notPublishable() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID tf = createPublished(examiner, bank, trueFalse("Archived soon"));
        for (int i = 0; i < 3; i++) {
            createPublished(examiner, bank, mcq("P " + i, List.of("algebra"), "a", "b"));
        }
        UUID paperId = UUID.fromString(read(api.postJson("/api/papers", paperBody(tf, bank, 3), examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
        api.post("/api/questions/" + tf + "/archive", examiner.session()).andExpect(status().isOk());

        assertThatThrownBy(() -> paperFacade.freeze(paperId))
                .isInstanceOfSatisfying(PaperNotPublishableException.class, e ->
                        assertThat(e.validation().problems().getFirst().message()).contains("ARCHIVED"));
    }

    @Test
    @DisplayName("QB-6 / P1-AC13: the student read model carries no correctness, accepted answers or keys")
    void studentViewsHaveNoKeys() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID mcqId = createPublished(examiner, bank, mcq("Pick", List.of(), "right", "wrong"));
        UUID tfId = createPublished(examiner, bank, trueFalse("True?"));
        Map<String, Object> fib = Map.of("stem", "H__O", "difficulty", "EASY", "tags", List.of(), "defaultMarks", 1,
                "payload", Map.of("kind", "FILL_BLANK", "blanks",
                        List.of(Map.of("accepted", List.of("secret-answer"), "mode", "EXACT"))));
        UUID fibId = createPublished(examiner, bank, fib);

        var views = content.studentViews(List.of(mcqId, tfId, fibId));
        String serialized = json.writeValueAsString(views);

        assertThat(views).hasSize(3);
        assertThat(serialized).doesNotContain("correct", "accepted", "secret-answer", "mode");
        assertThat(views.stream().collect(Collectors.toMap(v -> v.questionVersionId(), v -> v.blankCount())))
                .containsEntry(fibId, 1).containsEntry(tfId, 0);
    }
}
