package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** PRD AUTH-7: deactivation mid-attempt continues the attempt, flags the owner, and revokes once it ends. */
class DeactivationMidAttemptIT extends AttemptItSupport {

    private void deactivate(UUID userId) throws Exception {
        api.patchJson("/api/admin/users/" + userId, Map.of("status", "DEACTIVATED"), user(Role.ADMIN).session())
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("AUTH-7: a candidate deactivated mid-attempt keeps working, the exam is flagged, and sessions end with the attempt")
    void deferredUntilAttemptEnds() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        UUID attempt = started(exam, c);
        String item = firstItem(attempt, c, 1).get("itemKey").asString();

        deactivate(c.userId());

        save(attempt, c, item, 1, Map.of("kind", "TRUE_FALSE", "value", true)).andExpect(status().isOk());
        assertThat(outboxCount("proctoring.telemetry.flagged", attempt, "payload -> 'payload' ->> 'code'",
                "ACCOUNT_DEACTIVATED")).isEqualTo(1);

        api.post("/api/attempts/" + attempt + "/submit", c.session()).andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                api.get("/api/me", c.session()).andExpect(status().isUnauthorized()));
    }

    @Test
    @DisplayName("AUTH-7: without a running attempt, deactivation revokes the session immediately")
    void immediateWithoutAttempt() throws Exception {
        OpenExam exam = openExam(1);
        Candidate c = exam.candidate();
        api.get("/api/me", c.session()).andExpect(status().isOk());

        deactivate(c.userId());

        api.get("/api/me", c.session()).andExpect(status().isUnauthorized());
    }
}
