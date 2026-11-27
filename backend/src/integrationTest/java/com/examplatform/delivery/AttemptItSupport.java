package com.examplatform.delivery;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.delivery.application.AttemptTimekeeper;
import com.examplatform.delivery.application.SnapshotService;
import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;

/**
 * An exam whose entry window is open now, with candidates who each have their own browser session (PRD AUTH-6
 * keys the lock by the JWT {@code sid}). Times are moved in the database instead of swapping the shared context's
 * clock: publish requires a future T0, so the window is shifted after publishing.
 */
abstract class AttemptItSupport extends DeliveryItSupport {

    @Autowired SnapshotService snapshots;
    @Autowired AttemptTimekeeper timekeeper;
    @Autowired StringRedisTemplate redis;
    private final HttpClient http = HttpClient.newHttpClient();

    record Candidate(UUID userId, ApiClient.Session session, String sid) {
    }

    record OpenExam(Actor examiner, UUID examId, List<Candidate> candidates) {
        Candidate candidate() {
            return candidates.getFirst();
        }
    }

    Candidate session(UUID userId, String sid) {
        return new Candidate(userId, new ApiClient.Session(jwt.issue(userId, Role.STUDENT, sid), null), sid);
    }

    OpenExam openExam(int students, List<String> capabilities, Map<String, Object> overrides) throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 6, 3);
        List<UUID> members = new ArrayList<>();
        for (int i = 0; i < students; i++) {
            members.add(student(0, false));
        }
        Map<String, Object> body = new HashMap<>(examBody(paper, List.of(cohort(members)), List.of()));
        body.put("capabilities", capabilities);
        body.putAll(overrides);
        UUID exam = createExam(examiner, body);
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());
        openNow(exam);
        snapshots.generateFor(exam, clock.instant());
        List<Candidate> candidates = members.stream().map(id -> session(id, "sid-a-" + id)).toList();
        return new OpenExam(examiner, exam, candidates);
    }

    OpenExam openExam(int students) throws Exception {
        return openExam(students, List.of("LOCKDOWN"), Map.of());
    }

    /** Moves the window so that entry opened a minute ago (60-minute exam, 2-hour hard close). */
    void openNow(UUID examId) {
        Instant now = clock.instant();
        jdbc.sql("""
                        UPDATE delivery.exams SET entry_opens_at = :opens, entry_closes_at = :closes, hard_close_at = :hard
                         WHERE id = :id
                        """)
                .param("opens", java.sql.Timestamp.from(now.minus(Duration.ofMinutes(1))))
                .param("closes", java.sql.Timestamp.from(now.plus(Duration.ofMinutes(30))))
                .param("hard", java.sql.Timestamp.from(now.plus(Duration.ofHours(2))))
                .param("id", examId).update();
    }

    UUID attemptOf(UUID examId, UUID userId) {
        return jdbc.sql("SELECT id FROM delivery.exam_attempts WHERE exam_id = :e AND user_id = :u")
                .param("e", examId).param("u", userId).query(UUID.class).single();
    }

    /** Measurements that pass every step of a LOCKDOWN exam (PRD §5.6). */
    Map<String, Object> goodCheck() {
        Map<String, Object> check = new HashMap<>();
        check.put("clientSteps", Map.of("BROWSER", true, "NETWORK", true, "CLOCK", true, "DISPLAYS", true,
                "WEBCAM", true, "SCREEN_SHARE", true, "BASELINE", true, "FULLSCREEN", true));
        check.put("bandwidthKbps", 25_000);
        check.put("rttMs", 40);
        check.put("clockOffsetMs", -120);
        check.put("extendedDisplay", false);
        check.put("videoWidth", 1280);
        check.put("videoHeight", 720);
        check.put("displaySurface", "monitor");
        check.put("fullscreen", true);
        check.put("os", "Windows 11");
        return check;
    }

    UUID ready(OpenExam exam, Candidate candidate) throws Exception {
        UUID attempt = attemptOf(exam.examId(), candidate.userId());
        api.postJson("/api/attempts/" + attempt + "/system-check", goodCheck(), candidate.session())
                .andExpect(status().isOk());
        return attempt;
    }

    /** READY and started; returns the attempt ID. */
    UUID started(OpenExam exam, Candidate candidate) throws Exception {
        UUID attempt = ready(exam, candidate);
        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), candidate.session()).andExpect(status().isOk());
        return attempt;
    }

    /**
     * READY and started on a webcam-proctored exam: DPDP consent, a direct baseline upload, the check, then start
     * (PRD §5.6 steps 7-8).
     */
    UUID startedWithConsent(OpenExam exam, Candidate candidate) throws Exception {
        UUID attempt = attemptOf(exam.examId(), candidate.userId());
        String base = "/api/attempts/" + attempt;
        JsonNode consent = read(api.get(base + "/system-check/config", candidate.session())).get("consent");
        api.postJson(base + "/consent", Map.of("version", consent.get("version").asString(), "decision", "ACCEPTED"),
                candidate.session()).andExpect(status().isOk());
        JsonNode upload = read(api.post(base + "/baseline/presign", candidate.session()).andExpect(status().isOk()));
        if (upload(upload.get("url").asString(), json.convertValue(upload.get("fields"), Map.class)) != 204) {
            throw new IllegalStateException("baseline upload failed");
        }
        Map<String, Object> check = goodCheck();
        check.put("baselineKey", upload.get("key").asString());
        api.postJson(base + "/system-check", check, candidate.session()).andExpect(status().isOk());
        api.postJson(base + "/start", Map.of(), candidate.session()).andExpect(status().isOk());
        return attempt;
    }

    /** A browser-style POST-policy upload of a small JPEG straight to MinIO (AD-13). */
    int upload(String url, Map<?, ?> fields) throws Exception {
        String boundary = "----it" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Map.Entry<?, ?> field : fields.entrySet()) {
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey()
                    + "\"\r\n\r\n" + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        byte[] jpeg = new byte[2_000];
        Arrays.fill(jpeg, (byte) 0x5A);
        jpeg[0] = (byte) 0xFF;
        jpeg[1] = (byte) 0xD8;
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"b.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(jpeg);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    JsonNode state(UUID attempt, Candidate candidate) throws Exception {
        return read(api.get("/api/attempts/" + attempt + "/state", candidate.session()).andExpect(status().isOk()));
    }

    JsonNode section(UUID attempt, Candidate candidate, int ordinal) throws Exception {
        return read(api.get("/api/attempts/" + attempt + "/sections/" + ordinal, candidate.session())
                .andExpect(status().isOk()));
    }

    /** First item key and option IDs of the given section, as delivered. */
    JsonNode firstItem(UUID attempt, Candidate candidate, int ordinal) throws Exception {
        return section(attempt, candidate, ordinal).get("items").get(0);
    }

    org.springframework.test.web.servlet.ResultActions save(UUID attempt, Candidate candidate, String itemKey,
                                                            long seq, Map<String, Object> payload) throws Exception {
        return api.putJson("/api/attempts/" + attempt + "/answers/" + itemKey,
                Map.of("clientSeq", seq, "payload", payload), candidate.session());
    }

    /** Test-only time travel for a running attempt: its deadline (and any section deadline) passed {@code ago}. */
    void deadlinePassed(UUID attempt, Duration ago) {
        Instant deadline = clock.instant().minus(ago);
        jdbc.sql("""
                        UPDATE delivery.exam_attempts
                           SET deadline_at = CAST(:deadline AS timestamptz),
                               section_deadline_at = CASE WHEN section_deadline_at IS NULL THEN NULL ELSE CAST(:deadline AS timestamptz) END
                         WHERE id = :id
                        """)
                .param("deadline", java.sql.Timestamp.from(deadline)).param("id", attempt).update();
    }

    long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }
}
