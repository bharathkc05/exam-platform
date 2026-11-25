package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;

/** PRD §5.6, SYS-1, PRV-1, F13, F26 and P1 acceptance criteria 6-7. */
class SystemCheckIT extends AttemptItSupport {

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("§5.6: the config lists the steps the exam's capabilities require, with thresholds and the check window")
    void config() throws Exception {
        OpenExam exam = openExam(1);
        UUID attempt = attemptOf(exam.examId(), exam.candidate().userId());

        JsonNode config = read(api.get("/api/attempts/" + attempt + "/system-check/config", exam.candidate().session())
                .andExpect(status().isOk()));

        assertThat(config.get("requiredSteps").valueStream().map(JsonNode::asString).toList())
                .containsExactly("BROWSER", "NETWORK", "CLOCK", "DISPLAYS", "FULLSCREEN");
        assertThat(config.get("thresholds").get("maxRttMs").asInt()).isEqualTo(500);
        assertThat(config.get("thresholds").get("minDownlinkKbps").asInt()).isEqualTo(1000);
        assertThat(config.get("state").asString()).isEqualTo("NOT_STARTED");
        assertThat(config.get("consent").isNull()).isTrue();
        api.get("/api/attempts/" + attempt + "/system-check/config", session(student(0, false), "x").session())
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("P1-AC6 / SYS-1: an extended display fails step 4, the run is stored, and Start is impossible")
    void extendedDisplayFails() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        Map<String, Object> check = goodCheck();
        check.put("extendedDisplay", true);

        api.postJson("/api/attempts/" + attempt + "/system-check", check, c.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.steps.DISPLAYS.passed").value(false))
                .andExpect(jsonPath("$.steps.NETWORK.passed").value(true))
                .andExpect(jsonPath("$.state").value("NOT_STARTED"));

        assertThat(count("SELECT count(*) FROM delivery.system_checks WHERE attempt_id = :id AND NOT passed", attempt))
                .isEqualTo(1);
        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHECK_REQUIRED"));
    }

    @Test
    @DisplayName("§5.6 step 1-2 / NFR-9: the server re-checks the browser and network numbers instead of trusting the client")
    void serverRevalidates() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        Map<String, Object> slow = goodCheck();
        slow.put("rttMs", 650);

        api.postJson("/api/attempts/" + attempt + "/system-check", slow, c.session())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.steps.NETWORK.passed").value(false));
        api.perform(MockMvcRequestBuilders.post("/api/attempts/" + attempt + "/system-check")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; rv:133.0) Gecko/20100101 Firefox/133.0")
                        .contentType("application/json").content(json.writeValueAsString(goodCheck())), c.session())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.steps.BROWSER.passed").value(false));
    }

    @Test
    @DisplayName("§5.6 / §7.1: passing moves NOT_STARTED → READY for 60 minutes, is audited, and can be re-run")
    void passMarksReady() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        Instant before = clock.instant();

        JsonNode result = read(api.postJson("/api/attempts/" + attempt + "/system-check", goodCheck(), c.session())
                .andExpect(status().isOk()));
        assertThat(result.get("passed").asBoolean()).isTrue();
        assertThat(result.get("state").asString()).isEqualTo("READY");
        assertThat(Instant.parse(result.get("checkValidUntil").asString()))
                .isBetween(before.plus(Duration.ofMinutes(59)), before.plus(Duration.ofMinutes(61)));
        assertThat(outboxCount("audit.trail.immutable", attempt, "payload -> 'payload' ->> 'action'",
                "SYSTEM_CHECK_PASSED")).isEqualTo(1);

        api.postJson("/api/attempts/" + attempt + "/system-check", goodCheck(), c.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("READY"));
    }

    @Test
    @DisplayName("P1-AC7: sharing a window instead of the entire screen fails step 6")
    void windowShareFails() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN", "SCREEN_SHARE_REQUIRED"), Map.of());
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        Map<String, Object> check = goodCheck();
        check.put("displaySurface", "window");

        api.postJson("/api/attempts/" + attempt + "/system-check", check, c.session())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.steps.SCREEN_SHARE.passed").value(false))
                .andExpect(jsonPath("$.steps.SCREEN_SHARE.reason").value("Share your entire screen"));
    }

    @Test
    @DisplayName("PRV-1 / §5.6 steps 7-8: consent with the notice hash, then a direct baseline upload, then READY")
    void consentAndBaseline() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN", "WEBCAM_REQUIRED"), Map.of());
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        String base = "/api/attempts/" + attempt;

        JsonNode config = read(api.get(base + "/system-check/config", c.session()));
        JsonNode consent = config.get("consent");
        assertThat(consent.get("text").asString()).contains("webcam", "90 days");
        assertThat(config.get("requiredSteps").valueStream().map(JsonNode::asString).toList())
                .contains("WEBCAM", "CONSENT", "BASELINE");

        api.post(base + "/baseline/presign", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));
        api.postJson(base + "/consent", Map.of("version", "dpdp-notice-v0", "decision", "ACCEPTED"), c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONSENT_VERSION_MISMATCH"));
        api.postJson(base + "/consent", Map.of("version", consent.get("version").asString(), "decision", "ACCEPTED"),
                c.session()).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT text_sha256 FROM delivery.consents WHERE attempt_id = :id")
                .param("id", attempt).query(String.class).single()).isEqualTo(consent.get("sha256").asString());

        JsonNode upload = read(api.post(base + "/baseline/presign", c.session()).andExpect(status().isOk()));
        String key = upload.get("key").asString();
        assertThat(key).startsWith("evidence/" + exam.examId() + "/" + attempt + "/baseline-");
        assertThat(upload(upload.get("url").asString(), json.convertValue(upload.get("fields"), Map.class)))
                .isEqualTo(204);

        Map<String, Object> check = goodCheck();
        check.put("baselineKey", key);
        api.postJson(base + "/system-check", check, c.session())
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.steps.BASELINE.passed").value(true))
                .andExpect(jsonPath("$.steps.CONSENT.passed").value(true));
        assertThat(jdbc.sql("SELECT baseline_object_key FROM delivery.system_checks WHERE attempt_id = :id AND passed")
                .param("id", attempt).query(String.class).single()).isEqualTo(key);
    }

    @Test
    @DisplayName("F26: a declined consent blocks the proctored exam and shows the owner contact")
    void declinedConsent() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN", "WEBCAM_REQUIRED"), Map.of());
        Candidate c = exam.candidate();
        UUID attempt = attemptOf(exam.examId(), c.userId());
        String version = read(api.get("/api/attempts/" + attempt + "/system-check/config", c.session()))
                .get("consent").get("version").asString();

        api.postJson("/api/attempts/" + attempt + "/consent", Map.of("version", version, "decision", "DECLINED"),
                        c.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("DECLINED"))
                .andExpect(jsonPath("$.examOwnerContact").isNotEmpty());
        api.postJson("/api/attempts/" + attempt + "/system-check", goodCheck(), c.session())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.steps.CONSENT.passed").value(false));
    }

    @Test
    @DisplayName("§5.6: the check is closed after entryClosesAt")
    void windowClosed() throws Exception {
        OpenExam exam = openExam(1);
        UUID attempt = attemptOf(exam.examId(), exam.candidate().userId());
        jdbc.sql("UPDATE delivery.exams SET entry_closes_at = :closes WHERE id = :id")
                .param("closes", java.sql.Timestamp.from(clock.instant().minusSeconds(30)))
                .param("id", exam.examId()).update();

        api.postJson("/api/attempts/" + attempt + "/system-check", goodCheck(), exam.candidate().session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHECK_WINDOW_CLOSED"));
    }

    private int upload(String url, Map<?, ?> fields) throws Exception {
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
}
