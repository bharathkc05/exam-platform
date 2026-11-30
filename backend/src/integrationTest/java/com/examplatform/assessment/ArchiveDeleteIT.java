package com.examplatform.assessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.shared.security.Role;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** PRD QB-8 (archive/delete banks) and PAP-5 (archive/delete papers), with the narrowed invariant-5 trigger. */
class ArchiveDeleteIT extends AssessmentItSupport {

    @Autowired PaperFacade paperFacade;
    @Autowired JdbcClient jdbc;

    private UUID paper(Actor examiner, UUID questionId) throws Exception {
        Map<String, Object> body = Map.of("title", "Quiz", "sections", List.of(Map.of("title", "S1", "shuffleItems", false, "items", List.of(
                Map.of("selection", Map.of("kind", "FIXED", "questionId", questionId), "marks", 1)))));
        return UUID.fromString(read(api.postJson("/api/papers", body, examiner.session()).andExpect(status().isCreated()))
                .get("id").asString());
    }

    @Test
    @DisplayName("QB-8: an unused bank is deleted with all its questions, published ones included")
    void deleteUnusedBank() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        createPublished(examiner, bank, trueFalse("Is 3 odd?"));
        createDraft(examiner, bank, trueFalse("draft"));

        api.perform(delete("/api/banks/" + bank), user(Role.EXAMINER).session()).andExpect(status().isForbidden());
        api.perform(delete("/api/banks/" + bank), examiner.session()).andExpect(status().isNoContent());

        api.get("/api/banks/" + bank, examiner.session()).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM assessment.questions WHERE bank_id = :b").param("b", bank)
                .query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("QB-8: a bank used by a paper cannot be deleted (409 naming the paper); the database refuses too")
    void usedBankIsKept() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID question = createPublished(examiner, bank, trueFalse("Is 4 even?"));
        paper(examiner, question);

        api.perform(delete("/api/banks/" + bank), examiner.session())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BANK_IN_USE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Quiz")));
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM assessment.questions WHERE id = :id").param("id", question).update())
                .hasMessageContaining("used by a paper");
    }

    @Test
    @DisplayName("QB-8 / PAP-5: archive hides and restore brings back banks and papers, owner only")
    void archiveAndRestore() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID paper = paper(examiner, createPublished(examiner, bank, trueFalse("Is 5 odd?")));

        api.post("/api/banks/" + bank + "/archive", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isNotEmpty());
        api.post("/api/banks/" + bank + "/archive", user(Role.EXAMINER).session()).andExpect(status().isForbidden());
        api.post("/api/banks/" + bank + "/restore", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isEmpty());

        api.post("/api/papers/" + paper + "/archive", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isNotEmpty());
        api.post("/api/papers/" + paper + "/restore", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isEmpty());
    }

    @Test
    @DisplayName("PAP-5: a draft paper is deleted; a frozen one (used by a published exam) is not")
    void deletePapers() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID question = createPublished(examiner, bank, trueFalse("Is 6 even?"));
        UUID draft = paper(examiner, question);
        UUID frozen = paper(examiner, question);
        paperFacade.freeze(frozen);

        api.perform(delete("/api/papers/" + draft), examiner.session()).andExpect(status().isNoContent());
        api.get("/api/papers/" + draft, examiner.session()).andExpect(status().isNotFound());
        api.perform(delete("/api/papers/" + frozen), examiner.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAPER_FROZEN"));
    }
}
