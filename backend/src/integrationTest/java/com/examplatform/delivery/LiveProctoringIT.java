package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;

/** PRD LIV-1, LIV-2, LIV-8 and EXM-2 / AD-20 (live proctoring offered by default). */
class LiveProctoringIT extends AttemptItSupport {

    private static final List<String> LIVE = List.of("LOCKDOWN", "WEBCAM_REQUIRED", "SCREEN_SHARE_REQUIRED", "LIVE_PROCTORING");

    /** A bare client: no cookies and no CSRF token, like LiveKit's webhook sender. */
    private MockMvc bare;

    @BeforeEach
    void bareClient() {
        bare = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
    }

    /** Opens a live-proctored exam; each assignment maps a proctor to candidate indexes (empty: the whole exam). */
    private OpenExam liveExam(int students, Map<Actor, List<Integer>> assignments) throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 6, 3);
        List<UUID> members = new ArrayList<>();
        for (int i = 0; i < students; i++) {
            members.add(student(0, false));
        }
        Map<String, Object> body = new HashMap<>(examBody(paper, List.of(cohort(members)), List.of()));
        body.put("capabilities", LIVE);
        UUID exam = createExam(examiner, body);
        List<Map<String, Object>> rows = new ArrayList<>();
        assignments.forEach((proctor, indexes) -> rows.add(Map.of("proctorId", proctor.id(),
                "candidateIds", indexes.stream().map(members::get).toList())));
        api.putJson("/api/exams/" + exam + "/proctors", Map.of("assignments", rows), examiner.session())
                .andExpect(status().isOk());
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());
        openNow(exam);
        snapshots.generateFor(exam, clock.instant());
        return new OpenExam(examiner, exam, members.stream().map(id -> session(id, "sid-live-" + id)).toList());
    }

    private JsonNode claims(String jwt) {
        return json.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private String sign(byte[] body, String secret) throws Exception {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(LIVEKIT_KEY)
                .notBeforeTime(Date.from(now.minusSeconds(5))).expirationTime(Date.from(now.plusSeconds(300)))
                .claim("sha256", Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    private int webhook(byte[] body, String authorization) throws Exception {
        var request = MockMvcRequestBuilders.post("/internal/livekit/webhook")
                .contentType(MediaType.parseMediaType("application/webhook+json")).content(body);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return bare.perform(request).andReturn().getResponse().getStatus();
    }

    private byte[] event(String event, UUID examId, String identity, String trackSource) {
        Map<String, Object> e = new HashMap<>();
        e.put("event", event);
        e.put("id", "EV_" + UUID.randomUUID());
        e.put("createdAt", String.valueOf(clock.instant().getEpochSecond()));
        e.put("room", Map.of("name", "exam-" + examId, "sid", "RM_x"));
        e.put("participant", Map.of("identity", identity, "sid", "PA_x"));
        if (trackSource != null) {
            e.put("track", Map.of("sid", "TR_x", "type", "VIDEO", "source", trackSource));
        }
        return json.writeValueAsBytes(e);
    }

    private JsonNode tile(JsonNode grid, UUID candidateId) {
        for (JsonNode t : grid.get("tiles")) {
            if (t.get("candidateId").asString().equals(candidateId.toString())) {
                return t;
            }
        }
        throw new AssertionError("no tile for " + candidateId);
    }

    @Test
    @DisplayName("LIV-1: a candidate gets a publish-only, camera+screen token for their own running attempt; others get 404, a READY attempt 409")
    void candidateToken() throws Exception {
        Actor proctor = user(Role.PROCTOR);
        OpenExam exam = liveExam(2, Map.of(proctor, List.of()));
        Candidate c = exam.candidates().get(0);
        Candidate other = exam.candidates().get(1);
        UUID attempt = attemptOf(exam.examId(), c.userId());

        api.post("/api/attempts/" + attempt + "/livekit-token", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTEMPT_NOT_IN_PROGRESS"));
        startedWithConsent(exam, c);
        api.post("/api/attempts/" + attempt + "/livekit-token", other.session()).andExpect(status().isNotFound());
        api.post("/api/attempts/" + attempt + "/livekit-token", proctor.session()).andExpect(status().isForbidden());

        JsonNode token = read(api.post("/api/attempts/" + attempt + "/livekit-token", c.session()).andExpect(status().isOk()));
        assertThat(token.get("url").asString()).isEqualTo("wss://live.test");
        assertThat(token.get("identity").asString()).isEqualTo("c:" + attempt);
        JsonNode claims = claims(token.get("token").asString());
        assertThat(claims.get("iss").asString()).isEqualTo(LIVEKIT_KEY);
        assertThat(claims.get("sub").asString()).isEqualTo("c:" + attempt);
        JsonNode video = claims.get("video");
        assertThat(video.get("room").asString()).isEqualTo("exam-" + exam.examId());
        assertThat(video.get("canPublish").asBoolean()).isTrue();
        assertThat(video.get("canSubscribe").asBoolean()).isFalse();
        assertThat(video.get("canPublishData").asBoolean()).isFalse();
        assertThat(video.get("canPublishSources").valueStream().map(JsonNode::asString).toList())
                .containsExactly("camera", "screen_share");
        assertThat(token.toString()).doesNotContain(c.userId().toString());
    }

    @Test
    @DisplayName("LIV-1: an exam without LIVE_PROCTORING issues no SFU token")
    void notLive() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        api.post("/api/attempts/" + attempt + "/livekit-token", c.session()).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("LIV-2: an assigned proctor sees only their candidates, gets a hidden subscribe-only token (audited); others get 404")
    void proctorGridAndToken() throws Exception {
        Actor mine = user(Role.PROCTOR);
        Actor second = user(Role.PROCTOR);
        Actor stranger = user(Role.PROCTOR);
        OpenExam exam = liveExam(3, Map.of(mine, List.of(0, 1), second, List.of(2)));
        UUID attempt = startedWithConsent(exam, exam.candidates().get(0));

        JsonNode exams = read(api.get("/api/proctor/exams", mine.session()).andExpect(status().isOk()));
        assertThat(exams.valueStream().map(e -> e.get("examId").asString()).toList()).contains(exam.examId().toString());
        JsonNode none = read(api.get("/api/proctor/exams", stranger.session()).andExpect(status().isOk()));
        assertThat(none.valueStream().map(e -> e.get("examId").asString()).toList()).doesNotContain(exam.examId().toString());

        JsonNode grid = read(api.get("/api/proctor/exams/" + exam.examId() + "/live", mine.session()).andExpect(status().isOk()));
        assertThat(grid.get("tiles")).hasSize(2);
        assertThat(grid.get("recommendedPerProctor").asInt()).isEqualTo(30);
        JsonNode started = tile(grid, exam.candidates().get(0).userId());
        assertThat(started.get("attemptId").asString()).isEqualTo(attempt.toString());
        assertThat(started.get("state").asString()).isEqualTo("IN_PROGRESS");
        assertThat(started.get("band").asString()).isEqualTo("LOW");
        assertThat(started.get("connected").asBoolean()).isFalse();
        assertThat(started.get("proctorIds").valueStream().map(JsonNode::asString).toList()).containsExactly(mine.id().toString());
        assertThat(tile(grid, exam.candidates().get(1).userId()).get("state").asString()).isEqualTo("NOT_STARTED");
        assertThat(grid.toString()).doesNotContain("correct", "email");

        JsonNode adminGrid = read(api.get("/api/proctor/exams/" + exam.examId() + "/live", user(Role.ADMIN).session())
                .andExpect(status().isOk()));
        assertThat(adminGrid.get("tiles")).hasSize(3);
        assertThat(adminGrid.get("staff")).hasSize(2);

        api.get("/api/proctor/exams/" + exam.examId() + "/live", stranger.session()).andExpect(status().isNotFound());
        api.post("/api/proctor/exams/" + exam.examId() + "/livekit-token", stranger.session()).andExpect(status().isNotFound());
        api.get("/api/proctor/exams/" + exam.examId() + "/live", exam.examiner().session()).andExpect(status().isForbidden());

        JsonNode token = read(api.post("/api/proctor/exams/" + exam.examId() + "/livekit-token", mine.session())
                .andExpect(status().isOk()));
        JsonNode video = claims(token.get("token").asString()).get("video");
        assertThat(video.get("hidden").asBoolean()).isTrue();
        assertThat(video.get("canPublish").asBoolean()).isFalse();
        assertThat(video.get("canSubscribe").asBoolean()).isTrue();
        assertThat(outboxCount("audit.trail.immutable", exam.examId(), "payload -> 'payload' ->> 'action'",
                "LIVE_MONITORING_STARTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("LIV-2 / LIV-8: signed SFU webhooks drive tile presence and staff presence; unsigned or tampered ones get 401 and change nothing")
    void webhookPresence() throws Exception {
        Actor proctor = user(Role.PROCTOR);
        OpenExam exam = liveExam(1, Map.of(proctor, List.of()));
        Candidate c = exam.candidate();
        UUID attempt = startedWithConsent(exam, c);
        String identity = "c:" + attempt;

        byte[] joined = event("participant_joined", exam.examId(), identity, null);
        assertThat(webhook(joined, null)).isEqualTo(401);
        assertThat(webhook(joined, sign(joined, "wrong-secret-0123456789abcdef0123456789abcdef"))).isEqualTo(401);
        byte[] camera = event("track_published", exam.examId(), identity, "CAMERA");
        assertThat(webhook(camera, sign(joined, LIVEKIT_SECRET))).as("signature over another body").isEqualTo(401);
        assertThat(redis.hasKey("live:exam:" + exam.examId())).isFalse();

        assertThat(webhook(joined, sign(joined, LIVEKIT_SECRET))).isEqualTo(200);
        assertThat(webhook(camera, sign(camera, LIVEKIT_SECRET))).isEqualTo(200);
        byte[] screen = event("track_published", exam.examId(), identity, "SCREEN_SHARE");
        assertThat(webhook(screen, sign(screen, LIVEKIT_SECRET))).isEqualTo(200);
        byte[] staff = event("participant_joined", exam.examId(), "s:" + proctor.id(), null);
        assertThat(webhook(staff, sign(staff, LIVEKIT_SECRET))).isEqualTo(200);
        byte[] foreign = event("participant_joined", UUID.randomUUID(), "c:" + UUID.randomUUID(), null);
        assertThat(webhook(foreign, sign(foreign, LIVEKIT_SECRET))).as("unknown rooms are ignored").isEqualTo(200);

        JsonNode grid = read(api.get("/api/proctor/exams/" + exam.examId() + "/live", user(Role.ADMIN).session()));
        JsonNode t = tile(grid, c.userId());
        assertThat(t.get("connected").asBoolean()).isTrue();
        assertThat(t.get("camera").asBoolean()).isTrue();
        assertThat(t.get("screen").asBoolean()).isTrue();
        assertThat(grid.get("staff").get(0).get("online").asBoolean()).isTrue();
        assertThat(redis.getExpire("live:exam:" + exam.examId())).isPositive();

        byte[] left = event("participant_left", exam.examId(), identity, null);
        assertThat(webhook(left, sign(left, LIVEKIT_SECRET))).isEqualTo(200);
        JsonNode after = tile(read(api.get("/api/proctor/exams/" + exam.examId() + "/live", proctor.session())), c.userId());
        assertThat(after.get("connected").asBoolean()).isFalse();
        assertThat(after.get("camera").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("LIV-2: on a live exam a proctor may be assigned at most 50 candidates")
    void hardCap() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        Actor proctor = user(Role.PROCTOR);
        Map<String, Object> body = new HashMap<>(examBody(paper(examiner, 6, 3), List.of(), List.of(student(0, false))));
        body.put("capabilities", LIVE);
        UUID exam = createExam(examiner, body);
        List<UUID> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(UUID.randomUUID());
        }
        api.putJson("/api/exams/" + exam + "/proctors",
                Map.of("assignments", List.of(Map.of("proctorId", proctor.id(), "candidateIds", many))), examiner.session())
                .andExpect(status().isBadRequest());
        api.putJson("/api/exams/" + exam + "/proctors",
                Map.of("assignments", List.of(Map.of("proctorId", proctor.id(), "candidateIds", many.subList(0, 50)))),
                examiner.session()).andExpect(status().isOk());
    }
}
