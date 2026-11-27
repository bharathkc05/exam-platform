package com.examplatform.delivery.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.events.exam.ExamLifecycleEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ExamTest {

    static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");
    static final Instant T0 = NOW.plus(Duration.ofHours(2));

    static ExamWindow window() {
        return new ExamWindow(T0, T0.plus(Duration.ofMinutes(30)), T0.plus(Duration.ofHours(2)), 3600);
    }

    static ExamSettings settings(ExamWindow window) {
        return new ExamSettings("Midterm", null, UUID.randomUUID(), window, ProctoringPreset.NONE.capabilities(),
                false, 120, ResultReleaseMode.MANUAL, ResultVisibility.SCORE_ONLY, false, 30, 15, 90);
    }

    private static Exam draft() {
        return Exam.draft(UUID.randomUUID(), UUID.randomUUID(), settings(window()), NOW);
    }

    @Test
    @DisplayName("EXM-3: window ordering and length rules")
    void windowRules() {
        assertThat(window().violations()).isEmpty();
        assertThat(new ExamWindow(T0, T0, T0.plusSeconds(7200), 3600).violations())
                .contains("entryOpensAt must be before entryClosesAt");
        assertThat(new ExamWindow(T0, T0.plusSeconds(600), T0.plusSeconds(300), 60).violations())
                .contains("entryClosesAt must not be after hardCloseAt");
        assertThat(new ExamWindow(T0, T0.plusSeconds(60), T0.plusSeconds(1800), 3600).violations())
                .contains("hardCloseAt - entryOpensAt must be at least the duration");
    }

    @Test
    @DisplayName("EXM-1: settings outside the documented ranges are rejected")
    void settingsRanges() {
        ExamSettings bad = new ExamSettings(" ", null, null, window(), ProctoringPreset.NONE.capabilities(), true, 300,
                null, null, false, 5, 0, 10);
        assertThat(bad.violations(java.util.EnumSet.allOf(ProctoringCapability.class))).hasSize(7);
    }

    @Test
    @DisplayName("EXM-4/EXM-3: publish requires DRAFT and a future T0")
    void publish() {
        Exam exam = draft();
        exam.publish(NOW);
        assertThat(exam.status()).isEqualTo(ExamStatus.SCHEDULED);
        assertThatThrownBy(() -> exam.publish(NOW)).isInstanceOf(ExamRuleViolation.class);

        Exam late = draft();
        assertThatThrownBy(() -> late.publish(T0)).isInstanceOf(ExamRuleViolation.class)
                .hasMessageContaining("future");
    }

    @Test
    @DisplayName("EXM-4: unpublish only before snapshot generation begins")
    void unpublish() {
        Exam exam = draft();
        exam.publish(NOW);
        Instant snapshotStart = T0.minus(Duration.ofMinutes(30));
        assertThatThrownBy(() -> exam.unpublish(snapshotStart)).isInstanceOf(ExamRuleViolation.class);
        exam.unpublish(snapshotStart.minusSeconds(1));
        assertThat(exam.status()).isEqualTo(ExamStatus.DRAFT);

        exam.publish(NOW);
        exam.snapshotsRunning();
        assertThatThrownBy(() -> exam.unpublish(NOW)).isInstanceOf(ExamRuleViolation.class);
    }

    @Test
    @DisplayName("EXM-5 / F23: cancel from DRAFT or SCHEDULED only, emitting CANCELLED")
    void cancel() {
        Exam exam = draft();
        exam.publish(NOW);
        exam.cancel(NOW);
        assertThat(exam.status()).isEqualTo(ExamStatus.CANCELLED);
        assertThat(exam.drainEvents()).extracting(ExamLifecycleEvent::kind)
                .containsExactly(ExamLifecycleEvent.Kind.CANCELLED);

        Exam open = draft();
        open.publish(NOW);
        open.open(T0);
        assertThatThrownBy(() -> open.cancel(T0)).isInstanceOf(ExamRuleViolation.class);
    }

    @Test
    @DisplayName("§7.2: SCHEDULED → OPEN at T0, OPEN → CLOSED not before hard close, each emitting an event")
    void openAndClose() {
        Exam exam = draft();
        exam.publish(NOW);
        assertThatThrownBy(() -> exam.open(T0.minusSeconds(1))).isInstanceOf(ExamRuleViolation.class);
        exam.open(T0);
        assertThatThrownBy(() -> exam.close(T0.plusSeconds(60))).isInstanceOf(ExamRuleViolation.class);
        exam.close(window().hardCloseAt());

        assertThat(exam.status()).isEqualTo(ExamStatus.CLOSED);
        List<ExamLifecycleEvent> events = exam.drainEvents();
        assertThat(events).extracting(ExamLifecycleEvent::kind)
                .containsExactly(ExamLifecycleEvent.Kind.OPENED, ExamLifecycleEvent.Kind.CLOSED);
        assertThat(exam.drainEvents()).isEmpty();
    }

    @Test
    @DisplayName("EXM-1: only DRAFT exams can be reconfigured")
    void reconfigure() {
        Exam exam = draft();
        exam.publish(NOW);
        assertThatThrownBy(() -> exam.reconfigure(settings(window()))).isInstanceOf(ExamRuleViolation.class);
    }
}
