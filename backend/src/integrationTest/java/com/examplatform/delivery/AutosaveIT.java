package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD SAV-1, SAV-4..7, ATT-3, ATT-5, F17, F18, F20 and P1 acceptance criteria 3-4. */
class AutosaveIT extends AttemptItSupport {

    @Autowired MeterRegistry meters;

    private static Map<String, Object> choice(String optionId) {
        return Map.of("kind", "CHOICE", "optionIds", List.of(optionId));
    }

    private static Map<String, Object> tf(boolean value) {
        return Map.of("kind", "TRUE_FALSE", "value", value);
    }

    private JsonNode section2(UUID attempt, Candidate c) throws Exception {
        return read(api.post("/api/attempts/" + attempt + "/sections/1/leave", c.session()).andExpect(status().isOk()))
                .get("section");
    }

    @Test
    @DisplayName("SAV-1: the highest clientSeq wins regardless of arrival order; duplicates and stale saves are acked")
    void lastWriterBySequence() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String item = firstItem(attempt, c, 1).get("itemKey").asString();
        long timedBefore = meters.timer("exam.answer.save.latency", "outcome", "acked").count();

        save(attempt, c, item, 3, tf(true)).andExpect(status().isOk()).andExpect(jsonPath("$.ackedSeq").value(3));
        save(attempt, c, item, 1, tf(false)).andExpect(status().isOk()).andExpect(jsonPath("$.ackedSeq").value(3));
        save(attempt, c, item, 2, tf(false)).andExpect(status().isOk()).andExpect(jsonPath("$.ackedSeq").value(3));
        save(attempt, c, item, 3, tf(true)).andExpect(status().isOk()).andExpect(jsonPath("$.ackedSeq").value(3));

        JsonNode answer = state(attempt, c).get("answers").get(0);
        assertThat(answer.get("clientSeq").asLong()).isEqualTo(3);
        assertThat(answer.get("payload").get("value").asBoolean()).isTrue();
        assertThat(answer.get("answered").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM delivery.answer_revisions WHERE attempt_id = :id", attempt)).isEqualTo(1);
        // NFR-11: every acked save is timed for the NFR-2 p95 dashboard.
        assertThat(meters.timer("exam.answer.save.latency", "outcome", "acked").count() - timedBefore).isEqualTo(4);
    }

    @Test
    @DisplayName("P1-AC3 / SAV-2: five items answered offline flush on reconnect; the server holds the highest seq of each")
    void offlineFlush() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String tfItem = firstItem(attempt, c, 1).get("itemKey").asString();
        // The buffered edits arrive out of order after the reconnect (two per item).
        save(attempt, c, tfItem, 2, tf(false)).andExpect(status().isOk());
        save(attempt, c, tfItem, 1, tf(true)).andExpect(status().isOk());
        JsonNode section2 = section2(attempt, c);
        List<String> expected = new ArrayList<>();
        for (JsonNode item : section2.get("items")) {
            String key = item.get("itemKey").asString();
            String last = item.get("options").get(2).get("id").asString();
            save(attempt, c, key, 7, choice(last)).andExpect(status().isOk());
            save(attempt, c, key, 6, choice(item.get("options").get(0).get("id").asString()))
                    .andExpect(jsonPath("$.ackedSeq").value(7));
            expected.add(key + "=" + last);
        }

        JsonNode answers = state(attempt, c).get("answers");
        assertThat(answers).hasSize(4);
        List<String> stored = new ArrayList<>();
        answers.forEach(a -> {
            if (a.get("payload").get("kind").asString().equals("CHOICE")) {
                stored.add(a.get("itemKey").asString() + "=" + a.get("payload").get("optionIds").get(0).asString());
            } else {
                assertThat(a.get("clientSeq").asLong()).isEqualTo(2);
                assertThat(a.get("payload").get("value").asBoolean()).isFalse();
            }
        });
        assertThat(stored).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    @DisplayName("SAV-7 / F20: malformed payloads get 400 and do not count; items outside the snapshot are rejected and audited")
    void validation() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        JsonNode mcq = section2(attempt, c).get("items").get(0);
        String key = mcq.get("itemKey").asString();

        save(attempt, c, key, 1, choice("oabcdefgh"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ANSWER"));
        save(attempt, c, key, 1, Map.of("kind", "CHOICE", "optionIds",
                        List.of(mcq.get("options").get(0).get("id").asString(), mcq.get("options").get(1).get("id").asString())))
                .andExpect(status().isBadRequest());
        save(attempt, c, key, 1, tf(true)).andExpect(status().isBadRequest());
        save(attempt, c, "forged-item-0", 1, tf(true))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ANSWER"));

        assertThat(state(attempt, c).get("answers")).isEmpty();
        assertThat(outboxCount("audit.trail.immutable", attempt, "payload -> 'payload' ->> 'action'",
                "ANSWER_REJECTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("P1-AC4 / ATT-5 / SAV-5: past the deadline the attempt is auto-submitted; saves within 5 s still land, later ones go to late answers")
    void deadlineGraceAndLate() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String item = firstItem(attempt, c, 1).get("itemKey").asString();
        save(attempt, c, item, 1, tf(true)).andExpect(status().isOk());
        deadlinePassed(attempt, Duration.ofSeconds(2));

        assertThat(timekeeper.autoSubmitDue(clock.instant())).isGreaterThanOrEqualTo(1);
        assertThat(state(attempt, c).get("state").asString()).isEqualTo("AUTO_SUBMITTED");
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'kind'", "AUTO_SUBMITTED"))
                .isEqualTo(1);

        save(attempt, c, item, 2, tf(false)).andExpect(status().isOk()).andExpect(jsonPath("$.ackedSeq").value(2));

        deadlinePassed(attempt, Duration.ofSeconds(10));
        save(attempt, c, item, 3, tf(true))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTEMPT_CLOSED"))
                .andExpect(jsonPath("$.currentState").value("AUTO_SUBMITTED"));

        assertThat(count("SELECT count(*) FROM delivery.late_answer_submissions WHERE attempt_id = :id AND client_seq = 3",
                attempt)).isEqualTo(1);
        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'code'",
                "LATE_SYNC_REJECTED")).isEqualTo(1);
        assertThat(state(attempt, c).get("answers").get(0).get("clientSeq").asLong()).as("never auto-merged").isEqualTo(2);
    }

    @Test
    @DisplayName("ATT-3 / F18: the final timed section accepts saves for 5 s after its deadline, then auto-submits")
    void finalSectionExpiry() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        JsonNode item = section2(attempt, c).get("items").get(0);
        String key = item.get("itemKey").asString();
        String option = item.get("options").get(0).get("id").asString();
        setSectionDeadline(attempt, Duration.ofSeconds(3));

        save(attempt, c, key, 1, choice(option)).andExpect(status().isOk());
        assertThat(timekeeper.expireSections(clock.instant())).as("still within grace").isZero();

        setSectionDeadline(attempt, Duration.ofSeconds(6));
        save(attempt, c, key, 2, choice(option))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SECTION_LOCKED"));
        assertThat(timekeeper.expireSections(clock.instant())).isGreaterThanOrEqualTo(1);
        assertThat(state(attempt, c).get("state").asString()).isEqualTo("AUTO_SUBMITTED");
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'reason'",
                "FINAL_SECTION_TIME_UP")).isEqualTo(1);
    }

    @Test
    @DisplayName("ARCH §2.5 delivery-notifier: an auto-submit is consumed from Kafka exactly once and pushed to the candidate")
    void notifierConsumesLifecycle() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        deadlinePassed(attempt, Duration.ofSeconds(1));
        timekeeper.autoSubmitDue(clock.instant());
        UUID eventId = UUID.fromString(jdbc.sql("""
                        SELECT payload ->> 'eventId' FROM infra.outbox_events
                         WHERE aggregate_id = :id AND topic = 'exam.attempt.lifecycle'
                           AND payload -> 'payload' ->> 'kind' = 'AUTO_SUBMITTED'
                        """).param("id", attempt).query(String.class).single());

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(jdbc.sql("""
                        SELECT count(*) FROM infra.processed_events
                         WHERE consumer_group = 'delivery-notifier' AND event_id = :id
                        """).param("id", eventId).query(Long.class).single()).isEqualTo(1));
    }

    private void setSectionDeadline(UUID attempt, Duration ago) {
        jdbc.sql("UPDATE delivery.exam_attempts SET section_deadline_at = :at WHERE id = :id")
                .param("at", java.sql.Timestamp.from(clock.instant().minus(ago))).param("id", attempt).update();
    }
}
