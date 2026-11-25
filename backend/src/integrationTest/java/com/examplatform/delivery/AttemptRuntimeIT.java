package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.delivery.application.AttemptService;
import com.examplatform.delivery.application.AttemptViews;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD ATT-1..9, AUTH-6, SNP-4, QB-6, WMK-1 and P1 acceptance criteria 5, 9 and 13. */
class AttemptRuntimeIT extends AttemptItSupport {

    @Autowired AttemptService attemptService;

    @Test
    @DisplayName("ATT-1/ATT-2: start needs the access code, then sets the server deadline and delivers section 1")
    void startWithAccessCode() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN"), Map.of("accessCode", "OPEN-SESAME"));
        Candidate c = exam.candidate();
        UUID attempt = ready(exam, c);
        String start = "/api/attempts/" + attempt + "/start";

        api.postJson(start, Map.of("accessCode", "wrong"), c.session())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_CODE_INVALID"));
        Instant before = clock.instant();
        JsonNode started = read(api.postJson(start, Map.of("accessCode", "OPEN-SESAME"), c.session())
                .andExpect(status().isOk()));

        JsonNode state = started.get("attempt");
        assertThat(state.get("state").asString()).isEqualTo("IN_PROGRESS");
        assertThat(Instant.parse(state.get("deadline").asString()))
                .isBetween(before.plus(Duration.ofMinutes(60)), clock.instant().plus(Duration.ofMinutes(60)));
        assertThat(state.get("currentSection").asInt()).isEqualTo(1);
        assertThat(state.get("sections")).hasSize(2);
        assertThat(state.get("sections").get(1).get("status").asString()).isEqualTo("UPCOMING");
        assertThat(state.get("watermark").get("ip").asString()).startsWith("10.");
        assertThat(state.get("watermark").get("name").asString()).isNotBlank();
        assertThat(started.get("section").get("items")).hasSize(1);
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'kind'", "STARTED"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("P1-AC13 / QB-6 / SNP-4: student responses carry opaque option IDs only, never keys or stable IDs")
    void contract() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = ready(exam, c);
        String startJson = api.postJson("/api/attempts/" + attempt + "/start", Map.of(), c.session())
                .andReturn().getResponse().getContentAsString();
        String leaveJson = api.post("/api/attempts/" + attempt + "/sections/1/leave", c.session())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String stateJson = api.get("/api/attempts/" + attempt + "/state", c.session())
                .andReturn().getResponse().getContentAsString();

        for (String body : List.of(startJson, leaveJson, stateJson)) {
            assertThat(body).doesNotContain("\"correct\"", "opaqueToStable", "expectedOutput", "acceptedAnswers")
                    .doesNotContainPattern("\"o[a-z0-9]{8}\"");
        }
        JsonNode items = json.readTree(leaveJson).get("section").get("items");
        assertThat(items).hasSize(3);
        items.forEach(item -> {
            assertThat(item.get("options")).hasSize(3);
            item.get("options").forEach(o -> assertThat(o.get("text").asString()).isNotBlank());
        });
    }

    @Test
    @DisplayName("P1-AC5 / AUTH-6 / F5: a second browser is blocked; after the lock lapses it takes over with DEVICE_CHANGE and the first is cut off")
    void singleSession() throws Exception {
        OpenExam exam = openExam(1);
        Candidate a = exam.candidate();
        Candidate b = session(a.userId(), "sid-b-" + a.userId());
        UUID attempt = started(exam, a);
        String start = "/api/attempts/" + attempt + "/start";

        api.postJson(start, Map.of(), b.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXAM_OPEN_ELSEWHERE"));
        api.postJson(start, Map.of(), a.session()).andExpect(status().isOk()); // same session: plain resume
        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'code'",
                "DEVICE_CHANGE")).isZero();

        redis.delete("attempt:lock:" + attempt); // A silent for > 60 s
        api.postJson(start, Map.of(), b.session()).andExpect(status().isOk());

        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'code'",
                "DEVICE_CHANGE")).isEqualTo(1);
        String itemKey = firstItem(attempt, b, 1).get("itemKey").asString();
        save(attempt, a, itemKey, 1, Map.of("kind", "TRUE_FALSE", "value", true))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SESSION_REVOKED"));
        api.get("/api/attempts/" + attempt + "/state", a.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SESSION_REVOKED"));
        assertThat(heartbeat(a, attempt).sessionValid()).isFalse();
        assertThat(heartbeat(b, attempt).sessionValid()).isTrue();
        save(attempt, b, itemKey, 1, Map.of("kind", "TRUE_FALSE", "value", true)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("§6.2 crash recovery: the same browser session resuming after the lock lapsed raises no DEVICE_CHANGE")
    void sameSessionAfterCrash() throws Exception {
        OpenExam exam = openExam(1);
        Candidate a = exam.candidate();
        UUID attempt = started(exam, a);
        redis.delete("attempt:lock:" + attempt);

        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), a.session()).andExpect(status().isOk());
        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'code'",
                "DEVICE_CHANGE")).isZero();
    }

    @Test
    @DisplayName("ATT-3 / ATT-7: leaving locks the section; locked sections are read-only and later ones are closed")
    void sections() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String section1Item = firstItem(attempt, c, 1).get("itemKey").asString();

        api.get("/api/attempts/" + attempt + "/sections/2", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SECTION_LOCKED"));
        api.post("/api/attempts/" + attempt + "/sections/2/leave", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SECTION_LOCKED"));
        Instant before = clock.instant();
        JsonNode left = read(api.post("/api/attempts/" + attempt + "/sections/1/leave", c.session())
                .andExpect(status().isOk()));

        assertThat(left.get("attempt").get("currentSection").asInt()).isEqualTo(2);
        assertThat(Instant.parse(left.get("section").get("sectionDeadline").asString()))
                .isBetween(before.plusSeconds(1200), clock.instant().plusSeconds(1200));
        assertThat(section(attempt, c, 1).get("readOnly").asBoolean()).isTrue();
        save(attempt, c, section1Item, 1, Map.of("kind", "TRUE_FALSE", "value", true))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SECTION_LOCKED"));
        api.post("/api/attempts/" + attempt + "/sections/2/leave", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SECTION_LOCKED"));
    }

    @Test
    @DisplayName("ATT-8/9: submit returns a receipt; repeating it returns the same receipt; the attempt stops accepting answers")
    void submit() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String itemKey = firstItem(attempt, c, 1).get("itemKey").asString();

        JsonNode receipt = read(api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk()));
        assertThat(receipt.get("state").asString()).isEqualTo("SUBMITTED");
        assertThat(receipt.get("receiptId").asString()).matches("R(-[0-9A-Z]{4}){3}");
        api.post("/api/attempts/" + attempt + "/submit", c.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.receiptId").value(receipt.get("receiptId").asString()));
        assertThat(redis.hasKey("attempt:lock:" + attempt)).as("lock released").isFalse();

        save(attempt, c, itemKey, 1, Map.of("kind", "TRUE_FALSE", "value", true))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTEMPT_CLOSED"));
        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTEMPT_CLOSED"));
        assertThat(state(attempt, c).get("receiptId").asString()).isEqualTo(receipt.get("receiptId").asString());
    }

    @Test
    @DisplayName("P1-AC9 / ACC-2 / SPT-2: +25 % scales deadline and sections by 1.25, and accessibility mode disables the spotlight")
    void accommodation() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 6, 3);
        UUID student = student(25, true);
        Map<String, Object> body = new java.util.HashMap<>(examBody(paper, List.of(cohort(List.of(student))), List.of()));
        body.put("spotlightEnabled", true);
        UUID examId = createExam(examiner, body);
        api.post("/api/exams/" + examId + "/publish", examiner.session()).andExpect(status().isOk());
        openNow(examId);
        snapshots.generateFor(examId, clock.instant());
        OpenExam exam = new OpenExam(examiner, examId, List.of(session(student, "sid-acc-" + student)));
        Candidate c = exam.candidate();

        Instant before = clock.instant();
        UUID attempt = started(exam, c);
        JsonNode state = state(attempt, c);
        assertThat(Instant.parse(state.get("deadline").asString()))
                .isBetween(before.plus(Duration.ofMinutes(75)), clock.instant().plus(Duration.ofMinutes(75)));
        assertThat(state.get("sections").get(1).get("durationSeconds").asInt()).isEqualTo(1500);
        assertThat(state.get("display").get("spotlight").asBoolean()).isFalse();
        assertThat(state.get("display").get("accessibilityMode").asBoolean()).isTrue();

        Instant leaving = clock.instant();
        JsonNode left = read(api.post("/api/attempts/" + attempt + "/sections/1/leave", c.session()));
        assertThat(Instant.parse(left.get("section").get("sectionDeadline").asString()))
                .isBetween(leaving.plusSeconds(1500), clock.instant().plusSeconds(1500));
    }

    @Test
    @DisplayName("ATT-4 / ARCH §6.3: the heartbeat renews the lock and returns server time and the deadline")
    void heartbeatAck() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        redis.expire("attempt:lock:" + attempt, Duration.ofSeconds(5));

        AttemptViews.HeartbeatAck ack = heartbeat(c, attempt);

        assertThat(ack.sessionValid()).isTrue();
        assertThat(ack.deadline()).isEqualTo(Instant.parse(state(attempt, c).get("deadline").asString()));
        assertThat(redis.getExpire("attempt:lock:" + attempt)).isGreaterThan(50L);
        assertThat(redis.opsForZSet().score("hb:attempts", attempt.toString())).isNotNull();
    }

    private AttemptViews.HeartbeatAck heartbeat(Candidate candidate, UUID attempt) {
        CurrentUser user = new CurrentUser(candidate.userId(), Role.STUDENT, candidate.sid(),
                clock.instant().plusSeconds(600));
        return attemptService.heartbeat(user, attempt, "tab-1", 1);
    }
}
