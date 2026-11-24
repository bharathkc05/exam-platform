package com.examplatform.assessment;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.JwtService;
import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TestIdentities;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Authoring helpers for assessment integration tests, driven through the real HTTP API. */
abstract class AssessmentItSupport extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired JsonMapper json;
    @Autowired JwtService jwt;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;

    ApiClient api;

    @BeforeEach
    void assessmentSetUp() {
        api = new ApiClient(context, json);
    }

    record Actor(UUID id, ApiClient.Session session) {
    }

    Actor user(Role role) {
        UUID id = TestIdentities.persistUser(jdbc, ids, role);
        return new Actor(id, new ApiClient.Session(jwt.issue(id, role, "sid-" + id), null));
    }

    UUID createBank(Actor examiner) throws Exception {
        return UUID.fromString(read(api.postJson("/api/banks", Map.of("name", "Bank " + ids.next()), examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
    }

    static Map<String, Object> mcq(String stem, List<String> tags, String... optionTexts) {
        List<Map<String, Object>> options = new java.util.ArrayList<>();
        for (int i = 0; i < optionTexts.length; i++) {
            options.add(Map.of("text", optionTexts[i], "correct", i == 0));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("stem", stem);
        body.put("difficulty", "EASY");
        body.put("tags", tags);
        body.put("defaultMarks", 2);
        body.put("payload", Map.of("kind", "MCQ", "mode", "SINGLE", "options", options));
        return body;
    }

    static Map<String, Object> trueFalse(String stem) {
        return Map.of("stem", stem, "difficulty", "MEDIUM", "tags", List.of("logic"), "defaultMarks", 1,
                "payload", Map.of("kind", "TRUE_FALSE", "correct", true));
    }

    JsonNode createDraft(Actor examiner, UUID bankId, Map<String, Object> question) throws Exception {
        return read(api.postJson("/api/banks/" + bankId + "/questions", question, examiner.session())
                .andExpect(status().isCreated()));
    }

    UUID createPublished(Actor examiner, UUID bankId, Map<String, Object> question) throws Exception {
        UUID id = UUID.fromString(createDraft(examiner, bankId, question).get("id").asString());
        api.post("/api/questions/" + id + "/publish", examiner.session()).andExpect(status().isOk());
        return id;
    }

    JsonNode read(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
