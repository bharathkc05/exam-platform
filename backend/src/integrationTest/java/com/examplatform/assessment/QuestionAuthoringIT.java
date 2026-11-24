package com.examplatform.assessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.JsonNode;

/** PRD QB-1..QB-5, QB-7, AUD-1 (question publish), invariant 5. */
class QuestionAuthoringIT extends AssessmentItSupport {

    @Test
    @DisplayName("QB-1/QB-4: a draft gets stable option IDs, publishes as current, then is immutable")
    void draftPublishImmutable() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);

        JsonNode draft = createDraft(examiner, bank, mcq("2 + 2 = ?", List.of("Arithmetic"), "4", "3", "5"));
        assertThat(draft.get("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.get("versionNo").asInt()).isEqualTo(1);
        assertThat(draft.get("tags").get(0).asString()).isEqualTo("arithmetic");
        assertThat(draft.get("payload").get("options").get(0).get("id").asString()).matches("o[a-z0-9]{8}");
        String id = draft.get("id").asString();

        api.post("/api/questions/" + id + "/publish", examiner.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.current").value(true));
        api.putJson("/api/questions/" + id, mcq("changed", List.of(), "a", "b"), examiner.session())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUESTION_NOT_DRAFT"));

        assertThatThrownBy(() -> jdbc.sql("UPDATE assessment.questions SET stem = 'tampered' WHERE id = :id")
                .param("id", UUID.fromString(id)).update())
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("immutable");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM infra.outbox_events
                         WHERE topic = 'audit.trail.immutable' AND aggregate_id = :id
                           AND payload -> 'payload' ->> 'action' = 'QUESTION_PUBLISHED'
                        """).param("id", UUID.fromString(id)).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("QB-4 / F3: editing a published question creates version 2; publishing it moves 'current'")
    void newVersion() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID v1 = createPublished(examiner, bank, mcq("Capital of France?", List.of("geo"), "Paris", "Lyon"));

        JsonNode v2 = read(api.post("/api/questions/lineage/" + v1 + "/drafts", examiner.session())
                .andExpect(status().isCreated()));
        assertThat(v2.get("versionNo").asInt()).isEqualTo(2);
        assertThat(v2.get("payload").get("options").get(0).get("id").asString())
                .as("option IDs are stable across versions").isNotBlank();
        api.post("/api/questions/lineage/" + v1 + "/drafts", examiner.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(v2.get("id").asString()));

        api.putJson("/api/questions/" + v2.get("id").asString(),
                        mcq("Capital city of France?", List.of("geo"), "Paris", "Lyon", "Nice"), examiner.session())
                .andExpect(status().isOk());
        api.post("/api/questions/" + v2.get("id").asString() + "/publish", examiner.session()).andExpect(status().isOk());

        JsonNode versions = read(api.get("/api/questions/lineage/" + v1, examiner.session()));
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).get("current").asBoolean()).isFalse();
        assertThat(versions.get(0).get("stem").asString()).isEqualTo("Capital of France?");
        assertThat(versions.get(1).get("current").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("QB-3: invalid content is rejected on save with field paths; unsafe regex answers included")
    void validationOnSave() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        api.postJson("/api/banks/" + bank + "/questions", mcq("Pick", List.of(), "only one"), examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("payload.options"));

        Map<String, Object> fib = Map.of("stem", "The capital is ___", "difficulty", "EASY", "tags", List.of(),
                "defaultMarks", 1, "payload", Map.of("kind", "FILL_BLANK", "blanks",
                        List.of(Map.of("accepted", List.of("(.*a){12}"), "mode", "REGEX"))));
        api.postJson("/api/banks/" + bank + "/questions", fib, examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("payload.blanks[0].accepted[0]"));

        Map<String, Object> code = Map.of("stem", "Write code", "difficulty", "EASY", "tags", List.of(),
                "defaultMarks", 1, "payload", Map.of("kind", "CODE"));
        api.postJson("/api/banks/" + bank + "/questions", code, examiner.session())
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("AUTH-4 / PRD §2: only EXAMINERs author; only the bank owner may change its questions")
    void authorization() throws Exception {
        Actor owner = user(Role.EXAMINER);
        Actor otherExaminer = user(Role.EXAMINER);
        UUID bank = createBank(owner);

        api.get("/api/banks/" + bank, otherExaminer.session()).andExpect(status().isOk());
        api.postJson("/api/banks/" + bank + "/questions", trueFalse("Is the sky blue?"), otherExaminer.session())
                .andExpect(status().isForbidden());
        for (Role role : List.of(Role.STUDENT, Role.ADMIN, Role.PROCTOR)) {
            api.get("/api/banks", user(role).session()).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("QB-7 / QB-6: preview renders like a candidate (deterministic shuffle) and carries no answer key")
    void preview() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID bank = createBank(examiner);
        UUID id = createPublished(examiner, bank, mcq("Pick a prime", List.of(), "2", "4", "6", "8", "9"));

        String first = api.get("/api/questions/" + id + "/preview?seed=42", examiner.session())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String again = api.get("/api/questions/" + id + "/preview?seed=42", examiner.session())
                .andReturn().getResponse().getContentAsString();

        assertThat(first).isEqualTo(again).doesNotContain("\"correct\"");
        assertThat(json.readTree(first).get("optionOrder")).hasSize(5);
        assertThat(json.readTree(first).get("view").get("options")).hasSize(5);
    }

    @Test
    @DisplayName("QB-5: export/import round-trips a bank; any invalid item rejects the whole import")
    void importExport() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID source = createBank(examiner);
        createPublished(examiner, source, mcq("Q1", List.of("t"), "a", "b"));
        createPublished(examiner, source, trueFalse("Q2"));
        createDraft(examiner, source, trueFalse("draft, not exported"));

        JsonNode exported = read(api.get("/api/banks/" + source + "/export", examiner.session()).andExpect(status().isOk()));
        assertThat(exported.get("format").asString()).isEqualTo("examplatform.bank");
        assertThat(exported.get("questions")).hasSize(2);

        UUID target = createBank(examiner);
        api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/banks/" + target + "/import?publish=true")
                        .contentType("application/json").content(exported.toString()), examiner.session())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imported").value(2));
        assertThat(read(api.get("/api/banks/" + target + "/questions?status=PUBLISHED", examiner.session()))
                .get("items")).hasSize(2);

        String broken = exported.toString().replace("\"text\":\"b\"", "\"text\":\"a\"");
        api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/banks/" + target + "/import")
                        .contentType("application/json").content(broken), examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("questions[0].payload.options[1].text"));
        assertThat(read(api.get("/api/banks/" + target + "/questions", examiner.session())).get("items")).hasSize(2);
    }
}
