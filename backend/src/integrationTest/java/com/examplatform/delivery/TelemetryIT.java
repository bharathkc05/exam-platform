package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** PRD LCK-1..8, WMK-3, FLG-1 and the server side of P1 acceptance criterion 8 (proctoring telemetry ingestion). */
class TelemetryIT extends AttemptItSupport {

    @Autowired MeterRegistry meters;

    private static Map<String, Object> flag(int seq, String code, long durationMs, int count) {
        return Map.of("seq", seq, "code", code, "clientTime", "2026-11-25T09:00:00Z", "durationMs", durationMs,
                "count", count, "details", Map.of("trigger", "visibility"));
    }

    private String telemetry(UUID attempt) {
        return "/api/attempts/" + attempt + "/telemetry";
    }

    @Test
    @DisplayName("P1-AC8 / LCK-8 / FLG-1: debounced flags are stored once per (batch, seq) with duration and count, and published")
    void storedOnceAndPublished() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Map<String, Object> batch = Map.of("batchId", UUID.randomUUID(), "flags",
                List.of(flag(1, "FULLSCREEN_EXIT", 4_200, 1), flag(2, "TAB_SWITCH", 9_000, 3)));
        double countedBefore = meters.counter("proctoring.flags", "code", "TAB_SWITCH", "source", "CLIENT").count();

        api.postJson(telemetry(attempt), batch, c.session())
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.stored").value(2));
        api.postJson(telemetry(attempt), batch, c.session())
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.stored").value(0));

        assertThat(jdbc.sql("""
                        SELECT code || ':' || duration_ms || ':' || occurrences || ':' || severity || ':' || weight
                          FROM proctoring.risk_flags WHERE attempt_id = :id ORDER BY client_seq
                        """).param("id", attempt).query(String.class).list())
                .containsExactly("FULLSCREEN_EXIT:4200:1:MEDIUM:5", "TAB_SWITCH:9000:3:MEDIUM:5");
        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'source'", "CLIENT"))
                .isEqualTo(2);
        // NFR-11: flag rate per code, counted once by the review indexer.
        await().atMost(Duration.ofSeconds(30)).until(() ->
                meters.counter("proctoring.flags", "code", "TAB_SWITCH", "source", "CLIENT").count() - countedBefore >= 1);
    }

    @Test
    @DisplayName("FLG-2: server-observed codes, later-phase codes and unknown codes are refused from browsers")
    void refusesNonClientCodes() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);

        for (String code : List.of("DEVICE_CHANGE", "HEARTBEAT_LOST", "FACE_MISSING", "NOT_A_CODE")) {
            api.postJson(telemetry(attempt), Map.of("batchId", UUID.randomUUID(), "flags", List.of(flag(1, code, 0, 1))),
                    c.session()).andExpect(status().isBadRequest());
        }
        assertThat(count("SELECT count(*) FROM proctoring.risk_flags WHERE attempt_id = :id", attempt)).isZero();
    }

    @Test
    @DisplayName("FLG-1: only the attempt's owner may report, and nothing is stored once the attempt has ended")
    void ownershipAndEnded() throws Exception {
        OpenExam exam = openExam(2);
        Candidate owner = exam.candidates().get(0);
        Candidate other = exam.candidates().get(1);
        UUID attempt = started(exam, owner);
        Map<String, Object> batch = Map.of("batchId", UUID.randomUUID(), "flags", List.of(flag(1, "WATERMARK_TAMPERED", 0, 1)));

        api.postJson(telemetry(attempt), batch, other.session()).andExpect(status().isNotFound());
        api.post("/api/attempts/" + attempt + "/submit", owner.session()).andExpect(status().isOk());
        api.postJson(telemetry(attempt), batch, owner.session())
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.stored").value(0));
    }
}
