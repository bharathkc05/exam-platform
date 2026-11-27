package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.proctoring.application.HeartbeatMonitor;
import com.examplatform.proctoring.application.ReviewService;
import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD FLG-1..4, REV-1..6, RES-1 (holds), GRD-7, §7.3 and the server flags of FLG-2 (end to end through Kafka). */
class ReviewIT extends AttemptItSupport {

    @Autowired HeartbeatMonitor heartbeats;
    @Autowired ReviewService reviewService;

    private void telemetry(UUID attempt, Candidate c, String... codes) throws Exception {
        List<Map<String, Object>> flags = new java.util.ArrayList<>();
        for (int i = 0; i < codes.length; i++) {
            flags.add(Map.of("seq", i + 1, "code", codes[i], "durationMs", 3_000, "count", 1));
        }
        api.postJson("/api/attempts/" + attempt + "/telemetry", Map.of("batchId", UUID.randomUUID(), "flags", flags),
                c.session()).andExpect(status().isAccepted());
    }

    private UUID awaitCase(UUID attempt) {
        await().atMost(Duration.ofSeconds(30)).until(() -> caseId(attempt) != null);
        return caseId(attempt);
    }

    private UUID caseId(UUID attempt) {
        return jdbc.sql("SELECT id FROM proctoring.review_cases WHERE attempt_id = :a").param("a", attempt)
                .query(UUID.class).optional().orElse(null);
    }

    private boolean attemptFlag(UUID attempt, String column) {
        return jdbc.sql("SELECT " + column + " FROM delivery.exam_attempts WHERE id = :a").param("a", attempt)
                .query(Boolean.class).single();
    }

    private String path(UUID caseId, String action) {
        return "/api/review/cases/" + caseId + "/" + action;
    }

    @Test
    @DisplayName("FLG-3 / REV-1 / RES-1: MEDIUM risk opens a case that withholds the result; resolving CLEARED lifts the hold")
    void mediumOpensCaseAndHolds() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        telemetry(attempt, c, "TAB_SWITCH");
        assertThat(caseId(attempt)).as("5 points: LOW, no case").isNull();
        telemetry(attempt, c, "SCREEN_SHARE_ENDED");

        UUID caseId = awaitCase(attempt);
        await().atMost(Duration.ofSeconds(30)).until(() -> attemptFlag(attempt, "review_hold"));
        JsonNode queue = read(api.get("/api/review/cases?examId=" + exam.examId(), exam.examiner().session())
                .andExpect(status().isOk()));
        assertThat(queue).hasSize(1);
        assertThat(queue.get(0).get("band").asString()).isEqualTo("MEDIUM");
        assertThat(queue.get(0).get("score").asInt()).isEqualTo(20);
        assertThat(queue.get(0).get("candidateName").asString()).isNotBlank();

        api.postJson(path(caseId, "resolve"), Map.of("outcome", "CLEARED", "note", "ok"), exam.examiner().session())
                .andExpect(status().isConflict()); // must claim first
        api.post(path(caseId, "claim"), exam.examiner().session()).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.status").value("IN_REVIEW"));
        api.postJson(path(caseId, "resolve"), Map.of("outcome", "CLEARED", "note", "Share dropped by the OS"),
                exam.examiner().session()).andExpect(status().isOk()).andExpect(jsonPath("$.summary.status").value("RESOLVED"));
        await().atMost(Duration.ofSeconds(30)).until(() -> !attemptFlag(attempt, "review_hold"));
        assertThat(outboxCount("audit.trail.immutable", caseId, "payload -> 'payload' ->> 'action'",
                "REVIEW_CASE_RESOLVED")).isEqualTo(1);
    }

    @Test
    @DisplayName("FLG-3 / REV-1: a CRITICAL flag forces HIGH and a case; the timeline shows flags with source and duration")
    void criticalIsHigh() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        telemetry(attempt, c, "WATERMARK_TAMPERED");

        UUID caseId = awaitCase(attempt);
        JsonNode detail = read(api.get("/api/review/cases/" + caseId, exam.examiner().session()).andExpect(status().isOk()));
        assertThat(detail.get("summary").get("band").asString()).isEqualTo("HIGH");
        assertThat(detail.get("flags").get(0).get("code").asString()).isEqualTo("WATERMARK_TAMPERED");
        assertThat(detail.get("flags").get(0).get("source").asString()).isEqualTo("CLIENT");
        assertThat(detail.get("flags").get(0).get("durationMs").asLong()).isEqualTo(3_000);
    }

    @Test
    @DisplayName("REV-5 / GRD-7: a proctor's INVALIDATED escalates; the exam owner invalidates; delivery marks the attempt")
    void escalationAndInvalidation() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor proctor = user(Role.PROCTOR);
        Actor stranger = user(Role.PROCTOR);
        api.putJson("/api/exams/" + exam.examId() + "/proctors",
                Map.of("assignments", List.of(Map.of("proctorId", proctor.id(), "candidateIds", List.of()))),
                exam.examiner().session()).andExpect(status().isOk());
        telemetry(attempt, c, "EXTENDED_DISPLAY_DETECTED");
        UUID caseId = awaitCase(attempt);

        api.get("/api/review/cases/" + caseId, stranger.session()).andExpect(status().isNotFound());
        api.post(path(caseId, "claim"), proctor.session()).andExpect(status().isOk());
        api.postJson(path(caseId, "resolve"), Map.of("outcome", "INVALIDATED", "note", "Second screen in use"),
                        proctor.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.status").value("OPEN"))
                .andExpect(jsonPath("$.summary.escalated").value(true))
                .andExpect(jsonPath("$.notes[0].kind").value("ESCALATION"));

        api.post(path(caseId, "claim"), exam.examiner().session()).andExpect(status().isOk());
        api.postJson(path(caseId, "resolve"), Map.of("outcome", "INVALIDATED", "note", "Confirmed"),
                exam.examiner().session()).andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(30)).until(() -> attemptFlag(attempt, "invalidated"));

        Actor admin = user(Role.ADMIN);
        api.postJson(path(caseId, "reopen"), Map.of("text", "Appeal received"), exam.examiner().session())
                .andExpect(status().isForbidden());
        api.postJson(path(caseId, "reopen"), Map.of("text", "Appeal received"), admin.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.status").value("IN_REVIEW"));
        await().atMost(Duration.ofSeconds(30)).until(() -> !attemptFlag(attempt, "invalidated")
                && attemptFlag(attempt, "review_hold"));
    }

    @Test
    @DisplayName("REV-6: dismissing a false positive recomputes the score and band; the flag stays in the timeline")
    void dismissFlag() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        telemetry(attempt, c, "EXTENDED_DISPLAY_DETECTED");
        UUID caseId = awaitCase(attempt);
        String flagId = read(api.get("/api/review/cases/" + caseId, exam.examiner().session())).get("flags").get(0)
                .get("id").asString();

        api.postJson("/api/review/flags/" + flagId + "/dismiss", Map.of("text", "HDMI capture card, approved"),
                exam.examiner().session()).andExpect(status().isOk()).andExpect(jsonPath("$.dismissed").value(true));

        JsonNode detail = read(api.get("/api/review/cases/" + caseId, exam.examiner().session()));
        assertThat(detail.get("summary").get("score").asInt()).isZero();
        assertThat(detail.get("summary").get("band").asString()).isEqualTo("LOW");
        assertThat(detail.get("flags")).hasSize(1);
        api.postJson("/api/review/flags/" + flagId + "/dismiss", Map.of("text", "again"), exam.examiner().session())
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("§7.1 / FLG-2: a terminated attempt gets a case; DEVICE_CHANGE from delivery is stored as a SERVER flag")
    void terminatedAndServerFlags() throws Exception {
        OpenExam exam = openExam(1);
        Candidate a = exam.candidate();
        UUID attempt = started(exam, a);
        redis.delete("attempt:lock:" + attempt);
        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), session(a.userId(), "sid-other-" + a.userId()).session())
                .andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(30)).until(() -> count("""
                SELECT count(*) FROM proctoring.risk_flags WHERE attempt_id = :id AND code = 'DEVICE_CHANGE' AND source = 'SERVER'
                """, attempt) == 1);

        api.postJson("/api/proctor/attempts/" + attempt + "/terminate", Map.of("reason", "impersonation"),
                user(Role.ADMIN).session()).andExpect(status().isOk());
        UUID caseId = awaitCase(attempt);
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql(
                "SELECT submitted_at IS NOT NULL FROM proctoring.review_cases WHERE id = :c").param("c", caseId)
                .query(Boolean.class).single());
    }

    @Test
    @DisplayName("FLG-2: HEARTBEAT_LOST after 45 s of silence, raised once per silence")
    void heartbeatLost() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        var now = clock.instant().plus(Duration.ofMinutes(5)); // past the monitor's startup grace
        redis.opsForZSet().add("hb:attempts", attempt.toString(), now.minus(Duration.ofSeconds(50)).toEpochMilli());

        heartbeats.scan(now);
        heartbeats.scan(now.plusSeconds(5));

        assertThat(count("SELECT count(*) FROM proctoring.risk_flags WHERE attempt_id = :id AND code = 'HEARTBEAT_LOST'",
                attempt)).isEqualTo(1);
        redis.opsForZSet().add("hb:attempts", attempt.toString(), now.plusSeconds(10).toEpochMilli());
        heartbeats.scan(now.plusSeconds(20));
        assertThat(count("SELECT count(*) FROM proctoring.risk_flags WHERE attempt_id = :id AND code = 'HEARTBEAT_LOST'",
                attempt)).as("heartbeat resumed: no new flag").isEqualTo(1);
    }

    @Test
    @DisplayName("REV-4: a claim idle for 30 minutes is released; RES-3 flag summary counts flags and cases")
    void claimTimeoutAndSummary() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        telemetry(attempt, c, "EXTENDED_DISPLAY_DETECTED", "TAB_SWITCH");
        UUID caseId = awaitCase(attempt);
        api.post(path(caseId, "claim"), exam.examiner().session()).andExpect(status().isOk());
        jdbc.sql("UPDATE proctoring.review_cases SET last_activity_at = last_activity_at - interval '31 minutes' WHERE id = :c")
                .param("c", caseId).update();

        assertThat(reviewService.releaseStaleClaims(clock.instant())).isGreaterThanOrEqualTo(1);

        assertThat(jdbc.sql("SELECT status FROM proctoring.review_cases WHERE id = :c").param("c", caseId)
                .query(String.class).single()).isEqualTo("OPEN");
        JsonNode summary = read(api.get("/api/exams/" + exam.examId() + "/flag-summary", exam.examiner().session())
                .andExpect(status().isOk()));
        assertThat(summary.get("flagsByCode")).hasSize(2);
        assertThat(summary.get("casesByStatus").get("OPEN").asLong()).isEqualTo(1);
        assertThat(summary.get("attemptsByBand").get("MEDIUM").asLong()).isEqualTo(1);
    }
}
