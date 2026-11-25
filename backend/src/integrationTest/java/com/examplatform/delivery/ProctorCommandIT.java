package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** PRD §7.1, ATT-2, ATT-6, ACC-4, AUTH-6, LIV-4, F15, F16, F24 and P1 acceptance criterion 12. */
class ProctorCommandIT extends AttemptItSupport {

    private Instant deadline(UUID attempt) {
        return jdbc.sql("SELECT deadline_at FROM delivery.exam_attempts WHERE id = :id").param("id", attempt)
                .query(java.sql.Timestamp.class).single().toInstant();
    }

    private String proctor(String command, UUID attempt) {
        return "/api/proctor/attempts/" + attempt + "/" + command;
    }

    @Test
    @DisplayName("§7.1 / ATT-2: pause hides content and freezes the timer; resume adds the paused time to the deadline")
    void pauseResume() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor admin = user(Role.ADMIN);
        Instant before = deadline(attempt);

        api.postJson(proctor("pause", attempt), Map.of("reason", "suspicious noise"), admin.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("PAUSED_BY_PROCTOR"));
        api.get("/api/attempts/" + attempt + "/sections/1", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTEMPT_PAUSED"));
        jdbc.sql("UPDATE delivery.exam_attempts SET paused_at = paused_at - interval '120 seconds' WHERE id = :id")
                .param("id", attempt).update();

        api.postJson(proctor("resume", attempt), Map.of("reason", "cleared"), admin.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("IN_PROGRESS"));

        assertThat(Duration.between(before, deadline(attempt))).isBetween(Duration.ofSeconds(120), Duration.ofSeconds(122));
        assertThat(count("SELECT count(*) FROM delivery.attempt_time_adjustments WHERE attempt_id = :id", attempt))
                .isEqualTo(2);
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'kind'", "RESUMED"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("ATT-2 / ATT-6: an assigned proctor can grant compensatory time with a reason; others get 404; pause needs LIVE_PROCTORING")
    void extendByAssignedProctor() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor proctor = user(Role.PROCTOR);
        Actor stranger = user(Role.PROCTOR);
        api.putJson("/api/exams/" + exam.examId() + "/proctors",
                Map.of("assignments", List.of(Map.of("proctorId", proctor.id(), "candidateIds", List.of()))),
                exam.examiner().session()).andExpect(status().isOk());
        Instant before = deadline(attempt);

        api.postJson(proctor("extend", attempt), Map.of("reason", "outage", "minutes", 10), stranger.session())
                .andExpect(status().isNotFound());
        api.postJson(proctor("extend", attempt), Map.of("minutes", 10, "reason", " "), proctor.session())
                .andExpect(status().isBadRequest());
        api.postJson(proctor("extend", attempt), Map.of("reason", "outage", "minutes", 10), proctor.session())
                .andExpect(status().isOk());
        api.postJson(proctor("pause", attempt), Map.of("reason", "x"), proctor.session())
                .andExpect(status().isForbidden());

        assertThat(deadline(attempt)).isEqualTo(before.plus(Duration.ofMinutes(10)));
        assertThat(outboxCount("audit.trail.immutable", attempt, "payload -> 'payload' ->> 'action'",
                "ATTEMPT_EXTENDED")).isEqualTo(1);
    }

    @Test
    @DisplayName("P1-AC12 / F16: concurrent Pause and Submit: exactly one commits, the other gets 409 with the current state")
    void pauseSubmitRace() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor admin = user(Role.ADMIN);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls = List.of(
                    () -> {
                        go.await();
                        return api.postJson(proctor("pause", attempt), Map.of("reason", "race"), admin.session())
                                .andReturn().getResponse().getStatus();
                    },
                    () -> {
                        go.await();
                        return api.post("/api/attempts/" + attempt + "/submit", c.session())
                                .andReturn().getResponse().getStatus();
                    });
            List<Future<Integer>> futures = new ArrayList<>();
            calls.forEach(call -> futures.add(pool.submit(call)));
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        String state = jdbc.sql("SELECT status FROM delivery.exam_attempts WHERE id = :id").param("id", attempt)
                .query(String.class).single();
        assertThat(state).isIn("PAUSED_BY_PROCTOR", "SUBMITTED");
    }

    @Test
    @DisplayName("§7.1 / F23: terminate needs a reason, ends the attempt and releases the lock; the candidate is told on the next request")
    void terminate() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor admin = user(Role.ADMIN);

        api.postJson(proctor("terminate", attempt), Map.of("reason", "impersonation"), admin.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("TERMINATED"));
        api.postJson(proctor("terminate", attempt), Map.of("reason", "again"), admin.session())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"))
                .andExpect(jsonPath("$.currentState").value("TERMINATED"));
        assertThat(outboxCount("audit.trail.immutable", attempt, "payload -> 'payload' ->> 'action'",
                "ATTEMPT_TRANSITION_REJECTED")).as("rejections are audited (§7.1)").isEqualTo(1);
        assertThat(redis.hasKey("attempt:lock:" + attempt)).isFalse();
        api.get("/api/attempts/" + attempt + "/sections/1", c.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTEMPT_CLOSED"));
    }

    @Test
    @DisplayName("LIV-4 / F15: a pause longer than maxPauseMinutes resumes automatically and the paused time is added back")
    void autoResume() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Actor admin = user(Role.ADMIN);
        api.postJson(proctor("pause", attempt), Map.of("reason", "check"), admin.session()).andExpect(status().isOk());
        jdbc.sql("UPDATE delivery.exam_attempts SET paused_at = paused_at - interval '16 minutes' WHERE id = :id")
                .param("id", attempt).update();
        Instant before = deadline(attempt);

        assertThat(timekeeper.autoResume(clock.instant())).isGreaterThanOrEqualTo(1);

        assertThat(state(attempt, c).get("state").asString()).isEqualTo("IN_PROGRESS");
        assertThat(Duration.between(before, deadline(attempt))).isBetween(Duration.ofMinutes(16),
                Duration.ofMinutes(16).plusSeconds(2));
        assertThat(count("SELECT count(*) FROM delivery.attempt_time_adjustments WHERE attempt_id = :id AND kind = 'AUTO_RESUME'",
                attempt)).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-6: an admin force-release unblocks a second device and is audited")
    void forceRelease() throws Exception {
        OpenExam exam = openExam(1);
        Candidate a = exam.candidate();
        Candidate b = session(a.userId(), "sid-b-" + a.userId());
        UUID attempt = started(exam, a);
        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), b.session()).andExpect(status().isConflict());

        api.post("/api/admin/attempts/" + attempt + "/lock/release", user(Role.ADMIN).session())
                .andExpect(status().isOk());

        api.postJson("/api/attempts/" + attempt + "/start", Map.of(), b.session()).andExpect(status().isOk());
        assertThat(outboxCount("audit.trail.immutable", attempt, "payload -> 'payload' ->> 'action'",
                "SESSION_LOCK_FORCE_RELEASED")).isEqualTo(1);
    }

    @Test
    @DisplayName("ACC-4 / F24: raising extra time mid-attempt recomputes the running deadline; lowering it is refused")
    void accommodationMidAttempt() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        Instant before = deadline(attempt);
        String path = "/api/exams/" + exam.examId() + "/candidates/" + c.userId() + "/accommodation";

        api.putJson(path, Map.of("extraMinutes", 15, "accessibilityMode", false), exam.examiner().session())
                .andExpect(status().isOk());

        assertThat(deadline(attempt)).isEqualTo(before.plus(Duration.ofMinutes(15)));
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'kind'", "EXTENDED"))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM delivery.attempt_time_adjustments WHERE attempt_id = :id AND kind = 'ACCOMMODATION'",
                attempt)).isEqualTo(1);
        api.putJson(path, Map.of("extraMinutes", 5, "accessibilityMode", false), exam.examiner().session())
                .andExpect(status().isBadRequest());
    }
}
