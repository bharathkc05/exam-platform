package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.delivery.application.ExamLifecycleService;
import com.examplatform.delivery.application.GradingOrchestrator;
import com.examplatform.identity.application.PrivacyService;
import com.examplatform.proctoring.application.RetentionService;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.storage.ObjectStorage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD PRV-2, PRV-3, F27 and P2 acceptance criteria 7-8 (retention purge, export and erasure). */
class PrivacyIT extends AttemptItSupport {

    @Autowired GradingOrchestrator grading;
    @Autowired ExamLifecycleService lifecycle;
    @Autowired PrivacyService privacy;
    @Autowired RetentionService retention;
    @Autowired ObjectStorage storage;

    private final HttpClient http = HttpClient.newHttpClient();

    private UUID submittedAndGraded(OpenExam exam, Candidate c) throws Exception {
        UUID attempt = started(exam, c);
        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            grading.gradeDue(clock.instant());
            return "GRADED".equals(jdbc.sql("SELECT status FROM delivery.exam_attempts WHERE id = :id")
                    .param("id", attempt).query(String.class).single());
        });
        return attempt;
    }

    private void closeAndRelease(OpenExam exam) throws Exception {
        var now = clock.instant();
        jdbc.sql("UPDATE delivery.exams SET entry_opens_at = :o, entry_closes_at = :c, hard_close_at = :h WHERE id = :id")
                .param("o", Timestamp.from(now.minus(Duration.ofHours(3))))
                .param("c", Timestamp.from(now.minus(Duration.ofHours(2))))
                .param("h", Timestamp.from(now.minus(Duration.ofHours(1)))).param("id", exam.examId()).update();
        lifecycle.tick(now);
        api.post("/api/exams/" + exam.examId() + "/release", exam.examiner().session()).andExpect(status().isOk());
    }

    /** A proctor capture already in storage and registered, as Capture now leaves it. */
    private String evidence(UUID examId, UUID attemptId) {
        String key = "evidence/" + examId + "/" + attemptId + "/capture-" + UUID.randomUUID() + "-webcam.jpg";
        storage.put(EVIDENCE_BUCKET, key, new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, 3}, "image/jpeg");
        jdbc.sql("""
                        INSERT INTO proctoring.evidence_objects (id, attempt_id, exam_id, kind, object_key, size_bytes)
                        VALUES (:id, :attempt, :exam, 'MANUAL_CAPTURE', :key, 5)
                        """)
                .param("id", ids.next()).param("attempt", attemptId).param("exam", examId).param("key", key).update();
        return key;
    }

    private boolean stored(String key) {
        return storage.head(EVIDENCE_BUCKET, key).isPresent();
    }

    private JsonNode request(Candidate c, UUID id) throws Exception {
        for (JsonNode r : read(api.get("/api/me/privacy-requests", c.session()).andExpect(status().isOk()))) {
            if (r.get("id").asString().equals(id.toString())) {
                return r;
            }
        }
        throw new AssertionError("no request " + id);
    }

    private void awaitStatus(Candidate c, UUID id, String expected) {
        await().atMost(Duration.ofSeconds(30)).until(() -> expected.equals(request(c, id).get("status").asString()));
    }

    @Test
    @DisplayName("PRV-3: an export bundles profile, attempts with released scores, flags and the evidence list (no answers) behind an audited 5-minute link")
    void export() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = submittedAndGraded(exam, c);
        closeAndRelease(exam);
        evidence(exam.examId(), attempt);

        api.postJson("/api/me/privacy-requests", Map.of("kind", "EXPORT"), exam.examiner().session()).andExpect(status().isForbidden());
        JsonNode created = read(api.postJson("/api/me/privacy-requests", Map.of("kind", "EXPORT"), c.session())
                .andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asString());
        assertThat(created.get("dueAt").asString()).isNotBlank();
        awaitStatus(c, id, "COMPLETED");
        assertThat(request(c, id).get("exportReady").asBoolean()).isTrue();

        Candidate stranger = session(student(0, false), "sid-p");
        api.get("/api/me/privacy-requests/" + id + "/download", stranger.session()).andExpect(status().isNotFound());
        JsonNode link = read(api.get("/api/me/privacy-requests/" + id + "/download", c.session()).andExpect(status().isOk()));
        HttpResponse<String> file = http.send(HttpRequest.newBuilder(URI.create(link.get("url").asString())).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(file.statusCode()).isEqualTo(200);
        JsonNode export = json.readTree(file.body());
        assertThat(export.get("profile").get("id").asString()).isEqualTo(c.userId().toString());
        JsonNode first = export.get("attempts").get(0);
        assertThat(first.get("result").asString()).isEqualTo("RELEASED");
        assertThat(first.get("total").decimalValue()).isNotNull();
        assertThat(first.get("evidence").get(0).get("kind").asString()).isEqualTo("MANUAL_CAPTURE");
        assertThat(file.body()).doesNotContain("passwordHash", "\"correct", "payload", "evidence/");
        assertThat(outboxCount("audit.trail.immutable", id, "payload -> 'payload' ->> 'action'", "PRIVACY_EXPORT_DOWNLOADED")).isEqualTo(1);
    }

    @Test
    @DisplayName("PRV-3: erasure waits while a result is unreleased (reason shown), then deletes evidence, anonymizes the profile and ends sessions")
    void erasure() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = submittedAndGraded(exam, c);
        String key = evidence(exam.examId(), attempt);

        UUID id = UUID.fromString(read(api.postJson("/api/me/privacy-requests", Map.of("kind", "ERASURE"), c.session())
                .andExpect(status().isCreated())).get("id").asString());
        api.postJson("/api/me/privacy-requests", Map.of("kind", "ERASURE"), c.session()).andExpect(status().isConflict());
        awaitStatus(c, id, "DEFERRED");
        assertThat(request(c, id).get("deferralReason").asString()).contains("not been released");
        assertThat(stored(key)).isTrue();

        JsonNode admin = read(api.get("/api/admin/privacy-requests", user(Role.ADMIN).session()).andExpect(status().isOk()));
        assertThat(admin.valueStream().anyMatch(r -> r.get("id").asString().equals(id.toString()))).isTrue();

        closeAndRelease(exam);
        assertThat(privacy.retryDeferred()).isGreaterThanOrEqualTo(1);
        await().atMost(Duration.ofSeconds(30)).until(() -> "COMPLETED".equals(jdbc.sql(
                "SELECT status FROM identity.privacy_requests WHERE id = :id").param("id", id).query(String.class).single()));

        assertThat(stored(key)).isFalse();
        assertThat(count("SELECT count(*) FROM proctoring.evidence_objects WHERE attempt_id = :id AND purged_at IS NOT NULL", attempt))
                .isEqualTo(1);
        Map<String, Object> user = jdbc.sql("SELECT email, full_name, external_id, status, password_hash FROM identity.users WHERE id = :id")
                .param("id", c.userId()).query().singleRow();
        assertThat(user.get("status")).isEqualTo("ANONYMIZED");
        assertThat((String) user.get("email")).startsWith("erased-").endsWith("@anonymized.invalid");
        assertThat(user.get("full_name")).isEqualTo("Erased user");
        assertThat(user.get("external_id")).isNull();
        assertThat(user.get("password_hash")).isNull();
        api.get("/api/me", c.session()).andExpect(status().isUnauthorized());
        assertThat(count("SELECT count(*) FROM delivery.exam_attempts WHERE id = :id", attempt)).as("results stay, de-identified").isEqualTo(1);
    }

    @Test
    @DisplayName("PRV-2 / F27: evidence is purged N days after release, except attempts with an open review case, which wait for the resolution")
    void retentionPurge() throws Exception {
        OpenExam exam = openExam(2);
        UUID cleared = submittedAndGraded(exam, exam.candidates().get(0));
        UUID underReview = submittedAndGraded(exam, exam.candidates().get(1));
        String k1 = evidence(exam.examId(), cleared);
        String k2 = evidence(exam.examId(), underReview);
        api.post("/api/review/attempts/" + underReview + "/case", exam.examiner().session()).andExpect(status().isOk());
        closeAndRelease(exam);

        await().atMost(Duration.ofSeconds(30)).until(() -> count(
                "SELECT count(*) FROM proctoring.exam_retention WHERE exam_id = :id", exam.examId()) == 1);
        assertThat(jdbc.sql("SELECT retention_days FROM proctoring.exam_retention WHERE exam_id = :id")
                .param("id", exam.examId()).query(Integer.class).single()).isEqualTo(90);
        assertThat(retention.purgeDue()).as("not due yet").isZero();
        assertThat(stored(k1)).isTrue();

        jdbc.sql("UPDATE proctoring.exam_retention SET purge_due_at = now() - interval '1 minute' WHERE exam_id = :id")
                .param("id", exam.examId()).update();
        retention.purgeDue();
        assertThat(stored(k1)).isFalse();
        assertThat(stored(k2)).as("open case: purge deferred").isTrue();
        assertThat(count("SELECT count(*) FROM proctoring.exam_retention WHERE exam_id = :id AND completed_at IS NULL", exam.examId())).isEqualTo(1);

        UUID caseId = jdbc.sql("SELECT id FROM proctoring.review_cases WHERE attempt_id = :id").param("id", underReview)
                .query(UUID.class).single();
        Actor admin = user(Role.ADMIN);
        api.post("/api/review/cases/" + caseId + "/claim", admin.session()).andExpect(status().isOk());
        api.postJson("/api/review/cases/" + caseId + "/resolve", Map.of("outcome", "CLEARED", "note", "Nothing found"), admin.session())
                .andExpect(status().isOk());
        retention.purgeDue();
        assertThat(stored(k2)).isFalse();
        assertThat(count("SELECT count(*) FROM proctoring.exam_retention WHERE exam_id = :id AND completed_at IS NOT NULL", exam.examId())).isEqualTo(1);
        assertThat(outboxCount("audit.trail.immutable", exam.examId(), "payload -> 'payload' ->> 'action'", "EVIDENCE_PURGED"))
                .isGreaterThanOrEqualTo(2);
    }
}
