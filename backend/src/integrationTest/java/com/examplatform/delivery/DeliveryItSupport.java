package com.examplatform.delivery;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.JwtService;
import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TestIdentities;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds banks, papers, cohorts and exams through the real APIs for delivery integration tests. */
abstract class DeliveryItSupport extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired JsonMapper json;
    @Autowired JwtService jwt;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;

    ApiClient api;
    Instant t0;

    @BeforeEach
    void deliverySetUp() {
        api = new ApiClient(context, json);
        t0 = clock.instant().plus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS);
    }

    record Actor(UUID id, ApiClient.Session session) {
    }

    Actor user(Role role) {
        UUID id = TestIdentities.persistUser(jdbc, ids, role);
        return new Actor(id, new ApiClient.Session(jwt.issue(id, role, "sid-" + id), null));
    }

    /** A STUDENT with an optional profile default accommodation (PRD USR-4). */
    UUID student(int defaultExtraPct, boolean accessibility) {
        UUID id = TestIdentities.persistUser(jdbc, ids, Role.STUDENT);
        jdbc.sql("UPDATE identity.users SET default_extra_time_pct = :pct, default_accessibility_mode = :a11y WHERE id = :id")
                .param("pct", defaultExtraPct).param("a11y", accessibility).param("id", id).update();
        return id;
    }

    UUID cohort(List<UUID> members) {
        UUID id = ids.next();
        jdbc.sql("INSERT INTO identity.cohorts (id, code, name, created_by) VALUES (:id, :code, 'IT cohort', :by)")
                .param("id", id).param("code", "IT" + id.toString().substring(24).toUpperCase()).param("by", id).update();
        members.forEach(member -> addToCohort(id, member));
        return id;
    }

    void addToCohort(UUID cohortId, UUID userId) {
        jdbc.sql("INSERT INTO identity.cohort_members (cohort_id, user_id) VALUES (:c, :u)")
                .param("c", cohortId).param("u", userId).update();
    }

    /** A paper with one FIXED true/false item and a POOL of {@code poolCount} drawn from {@code poolSize} MCQs. */
    UUID paper(Actor examiner, int poolSize, int poolCount) throws Exception {
        UUID bank = UUID.fromString(read(api.postJson("/api/banks", Map.of("name", "B " + ids.next()), examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
        UUID tf = publish(examiner, bank, Map.of("stem", "True?", "difficulty", "EASY", "tags", List.of(),
                "defaultMarks", 1, "payload", Map.of("kind", "TRUE_FALSE", "correct", true)));
        for (int i = 0; i < poolSize; i++) {
            publish(examiner, bank, Map.of("stem", "Q" + i, "difficulty", "EASY", "tags", List.of("pool"),
                    "defaultMarks", 1, "payload", Map.of("kind", "MCQ", "mode", "SINGLE", "options", List.of(
                            Map.of("text", "right " + i, "correct", true), Map.of("text", "wrong " + i, "correct", false),
                            Map.of("text", "other " + i, "correct", false)))));
        }
        return UUID.fromString(read(api.postJson("/api/papers", Map.of("title", "Paper", "sections", List.of(
                        Map.of("title", "Fixed", "shuffleItems", false, "items", List.of(
                                Map.of("selection", Map.of("kind", "FIXED", "questionId", tf), "marks", 1))),
                        Map.of("title", "Pool", "shuffleItems", true, "durationSeconds", 1200, "items", List.of(
                                Map.of("selection", Map.of("kind", "POOL", "bankId", bank, "tagsAll", List.of("pool"),
                                        "count", poolCount), "marks", 2))))), examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
    }

    private UUID publish(Actor examiner, UUID bank, Map<String, Object> question) throws Exception {
        UUID id = UUID.fromString(read(api.postJson("/api/banks/" + bank + "/questions", question, examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
        api.post("/api/questions/" + id + "/publish", examiner.session()).andExpect(status().isOk());
        return id;
    }

    Map<String, Object> examBody(UUID paperId, List<UUID> cohorts, List<UUID> individuals) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", "Exam " + ids.next());
        body.put("paperId", paperId);
        body.put("cohortIds", cohorts);
        body.put("candidateIds", individuals);
        body.put("entryOpensAt", t0.toString());
        body.put("entryClosesAt", t0.plus(Duration.ofMinutes(30)).toString());
        body.put("hardCloseAt", t0.plus(Duration.ofHours(2)).toString());
        body.put("durationMinutes", 60);
        body.put("preset", "NONE");
        body.put("capabilities", new ArrayList<>(List.of("LOCKDOWN")));
        body.put("resultReleaseMode", "MANUAL");
        body.put("resultVisibility", "SCORE_ONLY");
        return body;
    }

    UUID createExam(Actor examiner, Map<String, Object> body) throws Exception {
        return UUID.fromString(read(api.postJson("/api/exams", body, examiner.session())
                .andExpect(status().isCreated())).get("id").asString());
    }

    long outboxCount(String topic, UUID aggregateId, String jsonPath, String value) {
        return jdbc.sql("SELECT count(*) FROM infra.outbox_events WHERE topic = :topic AND aggregate_id = :id AND "
                        + jsonPath + " = :value")
                .param("topic", topic).param("id", aggregateId).param("value", value)
                .query(Long.class).single();
    }

    JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
