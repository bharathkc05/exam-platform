package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperStatus;
import com.examplatform.delivery.application.ExamLifecycleService;
import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PRD EXM-1..5, EXM-7, ACC-1/4, USR-4, §7.2, RES-5, AUTH-4. */
class ExamLifecycleIT extends DeliveryItSupport {

    @Autowired PaperFacade papers;
    @Autowired ExamLifecycleService lifecycle;

    @Test
    @DisplayName("EXM-1/EXM-2: invalid configuration, capabilities the platform does not offer and unknown cohorts are rejected")
    void configurationValidation() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 3, 2);

        Map<String, Object> aiPreset = examBody(paper, List.of(), List.of(student(0, false)));
        aiPreset.remove("capabilities");
        aiPreset.put("preset", "AI_ONLY");
        api.postJson("/api/exams", aiPreset, examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message").value(org.hamcrest.Matchers.hasItem(
                        "AI_FACE_MONITORING is not enabled on this platform")));

        Map<String, Object> badWindow = examBody(paper, List.of(), List.of());
        badWindow.put("hardCloseAt", t0.plus(Duration.ofMinutes(10)).toString());
        api.postJson("/api/exams", badWindow, examiner.session()).andExpect(status().isBadRequest());

        api.postJson("/api/exams", examBody(paper, List.of(ids.next()), List.of()), examiner.session())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Unknown cohort IDs"));
        api.postJson("/api/exams", examBody(paper, List.of(), List.of(user(Role.PROCTOR).id())), examiner.session())
                .andExpect(status().isBadRequest());
        api.postJson("/api/exams", examBody(paper(user(Role.EXAMINER), 2, 1), List.of(), List.of()), examiner.session())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Paper not found among the exam owners' papers"));
    }

    @Test
    @DisplayName("EXM-4 / USR-4: publish freezes the paper and materializes cohort + individual candidates with attempts")
    void publishMaterializes() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 4, 2);
        UUID withDefaults = student(25, true);
        UUID plain = student(0, false);
        UUID individual = student(50, false);
        UUID cohort = cohort(List.of(withDefaults, plain));
        Map<String, Object> body = examBody(paper, List.of(cohort), List.of(individual));
        body.put("accessCode", "open-sesame");
        UUID exam = createExam(examiner, body);

        JsonNode published = read(api.post("/api/exams/" + exam + "/publish", examiner.session())
                .andExpect(status().isOk()));

        assertThat(published.get("status").asString()).isEqualTo("SCHEDULED");
        assertThat(published.get("accessCodeSet").asBoolean()).isTrue();
        assertThat(published.toString()).doesNotContain("open-sesame");
        assertThat(papers.summary(paper).orElseThrow().status()).isEqualTo(PaperStatus.FROZEN);
        JsonNode candidates = read(api.get("/api/exams/" + exam + "/candidates", examiner.session()));
        assertThat(candidates).hasSize(3);
        for (JsonNode c : candidates) {
            assertThat(c.get("attemptStatus").asString()).isEqualTo("NOT_STARTED");
            UUID id = UUID.fromString(c.get("userId").asString());
            if (id.equals(withDefaults)) {
                assertThat(c.get("extraSeconds").asInt()).isEqualTo(900);
                assertThat(c.get("accessibilityMode").asBoolean()).isTrue();
                assertThat(c.get("source").asString()).isEqualTo("COHORT");
            } else if (id.equals(individual)) {
                assertThat(c.get("extraSeconds").asInt()).isEqualTo(1800);
                assertThat(c.get("source").asString()).isEqualTo("INDIVIDUAL");
            }
        }
        assertThat(outboxCount("audit.trail.immutable", exam, "payload -> 'payload' ->> 'action'", "EXAM_PUBLISHED"))
                .isEqualTo(1);
        api.putJson("/api/exams/" + exam, body, examiner.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));
    }

    @Test
    @DisplayName("EXM-4: an exam needs at least one candidate; nothing is half-published")
    void noCandidates() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 3, 1);
        UUID exam = createExam(examiner, examBody(paper, List.of(cohort(List.of())), List.of()));
        api.post("/api/exams/" + exam + "/publish", examiner.session())
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("EXAM_HAS_NO_CANDIDATES"));
        assertThat(papers.summary(paper).orElseThrow().status()).as("freeze rolled back").isEqualTo(PaperStatus.DRAFT);
        api.get("/api/exams/" + exam, examiner.session()).andExpect(jsonPath("$.status").value("DRAFT"));
    }

    @Test
    @DisplayName("EXM-4: unpublish before snapshot generation returns to DRAFT and discards derived candidates")
    void unpublish() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID individual = student(0, false);
        UUID cohortMember = student(0, false);
        UUID exam = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(cohort(List.of(cohortMember))),
                List.of(individual)));
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());

        api.post("/api/exams/" + exam + "/unpublish", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DRAFT"));

        JsonNode candidates = read(api.get("/api/exams/" + exam + "/candidates", examiner.session()));
        assertThat(candidates).singleElement().satisfies(c -> {
            assertThat(c.get("userId").asString()).isEqualTo(individual.toString());
            assertThat(c.get("attemptId").isNull()).isTrue();
        });
    }

    @Test
    @DisplayName("EXM-5 / F23: cancel emits CANCELLED and shows on the candidate dashboard; OPEN exams cannot be cancelled")
    void cancel() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID candidate = student(0, false);
        UUID exam = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(), List.of(candidate)));
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());

        api.post("/api/exams/" + exam + "/cancel", examiner.session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(outboxCount("exam.lifecycle", exam, "payload -> 'payload' ->> 'kind'", "CANCELLED")).isEqualTo(1);
        ApiSession student = new ApiSession(candidate);
        api.get("/api/me/exams", student.session())
                .andExpect(jsonPath("$[0].examStatus").value("CANCELLED"))
                .andExpect(jsonPath("$[0].attemptStatus").value("NOT_STARTED"));

        UUID open = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(), List.of(student(0, false))));
        api.post("/api/exams/" + open + "/publish", examiner.session()).andExpect(status().isOk());
        lifecycle.tick(t0);
        api.post("/api/exams/" + open + "/cancel", examiner.session())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.currentState").value("OPEN"));
    }

    @Test
    @DisplayName("§7.2 / RES-5: the clock opens at T0 and closes after hard close + max extra time when no attempt started")
    void clock() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID exam = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(), List.of(student(10, false))));
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());

        lifecycle.tick(t0.minusSeconds(1));
        api.get("/api/exams/" + exam, examiner.session()).andExpect(jsonPath("$.status").value("SCHEDULED"));
        lifecycle.tick(t0);
        api.get("/api/exams/" + exam, examiner.session()).andExpect(jsonPath("$.status").value("OPEN"));
        assertThat(outboxCount("exam.lifecycle", exam, "payload -> 'payload' ->> 'kind'", "OPENED")).isEqualTo(1);

        java.time.Instant hardClose = t0.plus(Duration.ofHours(2));
        lifecycle.tick(hardClose.plusSeconds(359));
        api.get("/api/exams/" + exam, examiner.session()).andExpect(jsonPath("$.status").value("OPEN"));
        lifecycle.tick(hardClose.plusSeconds(360));
        api.get("/api/exams/" + exam, examiner.session()).andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(outboxCount("exam.lifecycle", exam, "payload -> 'payload' ->> 'kind'", "CLOSED")).isEqualTo(1);
    }

    @Test
    @DisplayName("ACC-1/ACC-4: accommodations in minutes or percent, at most +100%, audited; ADMIN may set them")
    void accommodations() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID candidate = student(0, false);
        UUID exam = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(), List.of(candidate)));
        String path = "/api/exams/" + exam + "/candidates/" + candidate + "/accommodation";

        api.putJson(path, Map.of("extraMinutes", 10, "accessibilityMode", false), examiner.session())
                .andExpect(status().isConflict());
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());

        api.putJson(path, Map.of("extraPercent", 25, "accessibilityMode", true, "notes", "scribe"), examiner.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extraSeconds").value(900))
                .andExpect(jsonPath("$.accessibilityMode").value(true));
        api.putJson(path, Map.of("extraMinutes", 61, "accessibilityMode", false), examiner.session())
                .andExpect(status().isBadRequest());
        api.putJson(path, Map.of("extraMinutes", 20, "accessibilityMode", true), user(Role.ADMIN).session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.extraMinutes").value(20));
        api.putJson(path, Map.of("extraMinutes", 5, "accessibilityMode", false), user(Role.EXAMINER).session())
                .andExpect(status().isNotFound());
        assertThat(outboxCount("audit.trail.immutable", exam, "payload -> 'payload' ->> 'action'",
                "ACCOMMODATION_CHANGED")).isEqualTo(2);
    }

    @Test
    @DisplayName("AUTH-4: students cannot manage exams; other examiners get 404; proctors must be PROCTOR accounts")
    void authorization() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID exam = createExam(examiner, examBody(paper(examiner, 3, 1), List.of(), List.of(student(0, false))));
        api.get("/api/exams", user(Role.STUDENT).session()).andExpect(status().isForbidden());
        api.get("/api/exams/" + exam, user(Role.EXAMINER).session()).andExpect(status().isNotFound());

        api.putJson("/api/exams/" + exam + "/proctors", Map.of("assignments", List.of(
                Map.of("proctorId", user(Role.STUDENT).id(), "candidateIds", List.of()))), examiner.session())
                .andExpect(status().isBadRequest());
        UUID proctor = user(Role.PROCTOR).id();
        api.putJson("/api/exams/" + exam + "/proctors", Map.of("assignments", List.of(
                Map.of("proctorId", proctor, "candidateIds", List.of()))), examiner.session())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].proctorId").value(proctor.toString()));

        Actor coOwner = user(Role.EXAMINER);
        api.putJson("/api/exams/" + exam + "/owners", Map.of("coOwnerIds", List.of(coOwner.id())), examiner.session())
                .andExpect(status().isOk());
        api.get("/api/exams/" + exam, coOwner.session()).andExpect(status().isOk());
    }

    @Test
    @DisplayName("PRD §6.1: the candidate dashboard lists requirements, effective duration and spotlight eligibility")
    void candidateDashboard() throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID candidate = student(25, true);
        Map<String, Object> body = examBody(paper(examiner, 3, 1), List.of(), List.of(candidate));
        body.put("capabilities", List.of("LOCKDOWN", "WEBCAM_REQUIRED", "SCREEN_SHARE_REQUIRED"));
        body.put("spotlightEnabled", true);
        body.put("accessCode", "secret-code");
        UUID exam = createExam(examiner, body);
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());

        JsonNode mine = read(api.get("/api/me/exams", new ApiSession(candidate).session()).andExpect(status().isOk()));
        assertThat(mine).singleElement().satisfies(e -> {
            assertThat(e.get("effectiveDurationMinutes").asInt()).isEqualTo(75);
            assertThat(e.get("accessCodeRequired").asBoolean()).isTrue();
            assertThat(e.get("spotlight").asBoolean()).as("SPT-2: accessibility disables spotlight").isFalse();
            assertThat(e.get("requirements")).hasSize(3);
        });
    }

    /** A token for an existing student account. */
    private final class ApiSession {
        private final UUID userId;

        ApiSession(UUID userId) {
            this.userId = userId;
        }

        com.examplatform.support.ApiClient.Session session() {
            return new com.examplatform.support.ApiClient.Session(jwt.issue(userId, Role.STUDENT, "sid-" + userId), null);
        }
    }
}
