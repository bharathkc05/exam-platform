package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.delivery.application.ExamLifecycleService;
import com.examplatform.delivery.application.GradingOrchestrator;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD GRD-1..7, RES-1..4, SAV-5 and P1 acceptance criteria 10-11, 13 (end to end). */
class GradingIT extends AttemptItSupport {

    @Autowired GradingOrchestrator grading;
    @Autowired ExamLifecycleService lifecycle;

    /** Answers the TF item with {@code tf}, and of the pool MCQs the first {@code right} correctly, the rest wrongly. */
    private void answer(UUID attempt, Candidate c, boolean tf, int right) throws Exception {
        String tfKey = firstItem(attempt, c, 1).get("itemKey").asString();
        save(attempt, c, tfKey, 1, Map.of("kind", "TRUE_FALSE", "value", tf)).andExpect(status().isOk());
        JsonNode items = read(api.post("/api/attempts/" + attempt + "/sections/1/leave", c.session())
                .andExpect(status().isOk())).get("section").get("items");
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = items.get(i);
            String wanted = i < right ? "right" : "wrong";
            String option = item.get("options").valueStream()
                    .filter(o -> o.get("text").asString().startsWith(wanted)).findFirst().orElseThrow()
                    .get("id").asString();
            save(attempt, c, item.get("itemKey").asString(), 1, Map.of("kind", "CHOICE", "optionIds", List.of(option)))
                    .andExpect(status().isOk());
        }
    }

    private void awaitGraded(UUID attempt) {
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            grading.gradeDue(clock.instant());
            return "GRADED".equals(attemptStatus(attempt));
        });
    }

    private String attemptStatus(UUID attempt) {
        return jdbc.sql("SELECT status FROM delivery.exam_attempts WHERE id = :id").param("id", attempt)
                .query(String.class).single();
    }

    private BigDecimal total(UUID attempt) {
        return jdbc.sql("SELECT total_score FROM delivery.exam_attempts WHERE id = :id").param("id", attempt)
                .query(BigDecimal.class).single();
    }

    /** Moves the window into the past so the exam clock closes the exam (attempts must be terminal, RES-5). */
    private void windowOver(UUID examId) {
        var now = clock.instant();
        jdbc.sql("UPDATE delivery.exams SET entry_opens_at = :o, entry_closes_at = :c, hard_close_at = :h WHERE id = :id")
                .param("o", Timestamp.from(now.minus(Duration.ofHours(3))))
                .param("c", Timestamp.from(now.minus(Duration.ofHours(2))))
                .param("h", Timestamp.from(now.minus(Duration.ofHours(1)))).param("id", examId).update();
        lifecycle.tick(now);
    }

    private String examStatus(UUID examId) {
        return jdbc.sql("SELECT status FROM delivery.exams WHERE id = :id").param("id", examId).query(String.class).single();
    }

    @Test
    @DisplayName("GRD-1..5: a submitted attempt is graded per item against its pinned version, with totals and history")
    void submitThenGraded() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        answer(attempt, c, true, 2); // TF 1 mark + 2 × 2 marks right + one wrong (no negative marks)
        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());

        awaitGraded(attempt);

        assertThat(total(attempt)).isEqualByComparingTo("5.00");
        assertThat(jdbc.sql("SELECT awarded || '/' || max_marks || ' ' || explanation FROM delivery.item_scores WHERE attempt_id = :id")
                .param("id", attempt).query(String.class).list())
                .hasSize(4).contains("1.00/1.00 Correct", "0.00/2.00 Incorrect");
        assertThat(count("SELECT count(*) FROM delivery.score_history WHERE attempt_id = :id AND reason = 'INITIAL_GRADING'",
                attempt)).isEqualTo(1);
        assertThat(outboxCount("exam.attempt.lifecycle", attempt, "payload -> 'payload' ->> 'kind'", "GRADED")).isEqualTo(1);
    }

    @Test
    @DisplayName("SAV-5: an attempt auto-submitted at its deadline is not graded before deadline + 5 s")
    void waitsForGrace() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        deadlinePassed(attempt, Duration.ofSeconds(1));
        timekeeper.autoSubmitDue(clock.instant());

        assertThat(grading.gradeIfDue(attempt, clock.instant())).isFalse();
        assertThat(attemptStatus(attempt)).isEqualTo("AUTO_SUBMITTED");

        deadlinePassed(attempt, Duration.ofSeconds(10));
        awaitGraded(attempt);
        assertThat(total(attempt)).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("P1-AC11 / GRD-6: a corrected key re-scores every affected attempt and keeps old/new/reason/actor history")
    void regrade() throws Exception {
        OpenExam exam = openExam(2);
        Candidate saidTrue = exam.candidates().get(0);
        Candidate saidFalse = exam.candidates().get(1);
        UUID a1 = started(exam, saidTrue);
        UUID a2 = started(exam, saidFalse);
        answer(a1, saidTrue, true, 0);
        answer(a2, saidFalse, false, 0);
        api.post("/api/attempts/" + a1 + "/submit", saidTrue.session()).andExpect(status().isOk());
        api.post("/api/attempts/" + a2 + "/submit", saidFalse.session()).andExpect(status().isOk());
        awaitGraded(a1);
        awaitGraded(a2);
        assertThat(total(a1)).isEqualByComparingTo("1.00");
        assertThat(total(a2)).isEqualByComparingTo("0.00");
        JsonNode tfItem = json.readTree(jdbc.sql("SELECT content::text FROM delivery.paper_snapshots WHERE attempt_id = :id")
                .param("id", a1).query(String.class).single()).get("sections").get(0).get("items").get(0);
        String regrades = "/api/exams/" + exam.examId() + "/regrades";

        api.postJson(regrades, Map.of("paperItemId", tfItem.get("paperItemId").asString(),
                        "questionId", tfItem.get("questionVersionId").asString(),
                        "payloadOverride", Map.of("kind", "MCQ", "mode", "SINGLE", "options", List.of()),
                        "reason", "wrong type"), exam.examiner().session())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OVERRIDE_REJECTED"));
        api.postJson(regrades, Map.of("paperItemId", tfItem.get("paperItemId").asString(),
                        "questionId", tfItem.get("questionVersionId").asString(),
                        "payloadOverride", Map.of("kind", "TRUE_FALSE", "correct", false),
                        "reason", "Key was inverted"), exam.examiner().session())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.affectedAttempts").value(2))
                .andExpect(jsonPath("$.regraded").value(2));

        assertThat(total(a1)).isEqualByComparingTo("0.00");
        assertThat(total(a2)).isEqualByComparingTo("1.00");
        JsonNode history = read(api.get("/api/exams/" + exam.examId() + "/attempts/" + a1 + "/score-history",
                exam.examiner().session()).andExpect(status().isOk()));
        assertThat(history).hasSize(2);
        assertThat(history.get(1).get("oldTotal").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(history.get(1).get("newTotal").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(history.get(1).get("reason").asString()).isEqualTo("Key was inverted");
        assertThat(history.get(1).get("actorId").asString()).isEqualTo(exam.examiner().id().toString());
        assertThat(outboxCount("audit.trail.immutable", exam.examId(), "payload -> 'payload' ->> 'action'",
                "REGRADE_REQUESTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("RES-1 / RES-2 / P1-AC13: results stay hidden until a MANUAL release; FULL_REVIEW shows answers and marks, never keys")
    void manualReleaseAndFullReview() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN"), Map.of("resultVisibility", "FULL_REVIEW"));
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        answer(attempt, c, true, 3);
        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());
        awaitGraded(attempt);
        String result = "/api/me/results/" + attempt;

        api.get(result, c.session()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESULTS_NOT_RELEASED"));
        windowOver(exam.examId());
        assertThat(examStatus(exam.examId())).isEqualTo("CLOSED");
        api.post("/api/exams/" + exam.examId() + "/release", exam.examiner().session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESULTS_RELEASED"));

        String body = api.get(result, c.session()).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode mine = json.readTree(body);
        assertThat(mine.get("status").asString()).isEqualTo("RELEASED");
        assertThat(mine.get("total").decimalValue()).isEqualByComparingTo("7.00");
        assertThat(mine.get("max").decimalValue()).isEqualByComparingTo("7.00");
        assertThat(mine.get("sections")).hasSize(2);
        assertThat(mine.get("items")).hasSize(4);
        assertThat(mine.get("items").get(1).get("answer").get("kind").asString()).isEqualTo("CHOICE");
        // RES-2 (invariant 2 exception): after release the correct answer is shown, in the candidate's opaque IDs.
        assertThat(mine.get("items").get(0).get("correctAnswer").get("value").asBoolean()).isTrue();
        JsonNode mcq = mine.get("items").get(1);
        String rightOption = mcq.get("options").valueStream().filter(o -> o.get("text").asString().startsWith("right"))
                .findFirst().orElseThrow().get("id").asString();
        assertThat(mcq.get("correctAnswer").get("optionIds").get(0).asString()).isEqualTo(rightOption);
        assertThat(body).doesNotContain("\"correct\"").doesNotContainPattern("\"o[a-z0-9]{8}\"");
        assertThat(outboxCount("exam.lifecycle", exam.examId(), "payload -> 'payload' ->> 'kind'", "RESULTS_RELEASED"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("RES-1 / RES-2: AT_HARD_CLOSE releases automatically; SCORE_ONLY shows the total only")
    void automaticReleaseScoreOnly() throws Exception {
        OpenExam exam = openExam(1, List.of("LOCKDOWN"), Map.of("resultReleaseMode", "AT_HARD_CLOSE"));
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        answer(attempt, c, false, 1);
        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());
        awaitGraded(attempt);

        windowOver(exam.examId()); // closes
        lifecycle.tick(clock.instant()); // releases

        assertThat(examStatus(exam.examId())).isEqualTo("RESULTS_RELEASED");
        api.get("/api/me/results/" + attempt, c.session()).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2.0))
                .andExpect(jsonPath("$.sections").isEmpty())
                .andExpect(jsonPath("$.items").isEmpty());
        api.post("/api/exams/" + exam.examId() + "/release", exam.examiner().session())
                .andExpect(status().isConflict());
        api.post("/api/exams/" + exam.examId() + "/archive", exam.examiner().session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ARCHIVED"));
    }

    @Test
    @DisplayName("RES-3 / RES-4: dashboard counts, absentees, score statistics and item stats; CSV export per candidate")
    void dashboardAndCsv() throws Exception {
        OpenExam exam = openExam(3);
        Candidate good = exam.candidates().get(0);
        Candidate weak = exam.candidates().get(1);
        UUID a1 = started(exam, good);
        UUID a2 = started(exam, weak);
        answer(a1, good, true, 3);
        answer(a2, weak, false, 0);
        api.post("/api/attempts/" + a1 + "/submit", good.session()).andExpect(status().isOk());
        api.post("/api/attempts/" + a2 + "/submit", weak.session()).andExpect(status().isOk());
        awaitGraded(a1);
        awaitGraded(a2);
        windowOver(exam.examId());

        JsonNode dashboard = read(api.get("/api/exams/" + exam.examId() + "/dashboard", exam.examiner().session())
                .andExpect(status().isOk()));
        assertThat(dashboard.get("attemptsByState").get("GRADED").asLong()).isEqualTo(2);
        assertThat(dashboard.get("absent").asLong()).isEqualTo(1);
        assertThat(dashboard.get("scores").get("graded").asInt()).isEqualTo(2);
        assertThat(dashboard.get("scores").get("max").decimalValue()).isEqualByComparingTo("7.00");
        assertThat(dashboard.get("scores").get("min").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(dashboard.get("scores").get("histogramByTenPercent").get(9).asInt()).isEqualTo(1);
        assertThat(dashboard.get("items").size()).isGreaterThanOrEqualTo(4);

        String csv = api.get("/api/exams/" + exam.examId() + "/results.csv", exam.examiner().session())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(csv.lines().toList()).hasSize(4);
        assertThat(csv.lines().findFirst().orElseThrow()).startsWith("candidate_name,external_id,result_status");
        assertThat(csv).contains(",ABSENT,", ",GRADED,GRADED,7.00,7.00,100.00,");
    }

    @Test
    @DisplayName("SAV-5: accepting a late answer applies it and re-scores the graded attempt (audited)")
    void acceptLateAnswer() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String tfKey = firstItem(attempt, c, 1).get("itemKey").asString();
        save(attempt, c, tfKey, 1, Map.of("kind", "TRUE_FALSE", "value", false)).andExpect(status().isOk());
        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());
        save(attempt, c, tfKey, 2, Map.of("kind", "TRUE_FALSE", "value", true)).andExpect(status().isConflict());
        awaitGraded(attempt);
        assertThat(total(attempt)).isEqualByComparingTo("0.00");
        JsonNode late = read(api.get("/api/exams/" + exam.examId() + "/late-answers", exam.examiner().session())).get(0);

        api.postJson("/api/attempts/" + attempt + "/late-answers/" + late.get("id").asString() + "/decision",
                        Map.of("decision", "ACCEPTED"), exam.examiner().session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("ACCEPTED"));

        assertThat(total(attempt)).isEqualByComparingTo("1.00");
        assertThat(count("SELECT count(*) FROM delivery.score_history WHERE attempt_id = :id AND reason = 'LATE_ANSWER_ACCEPTED'",
                attempt)).isEqualTo(1);
        api.postJson("/api/attempts/" + attempt + "/late-answers/" + late.get("id").asString() + "/decision",
                Map.of("decision", "IGNORED"), exam.examiner().session()).andExpect(status().isConflict());
    }
}
