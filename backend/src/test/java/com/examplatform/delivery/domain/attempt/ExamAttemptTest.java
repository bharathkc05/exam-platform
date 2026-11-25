package com.examplatform.delivery.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ExamAttemptTest {

    private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");
    private static final Duration DURATION = Duration.ofMinutes(60);
    private static final Instant ENTRY_CLOSES = T0.plus(Duration.ofMinutes(30));
    private static final Instant HARD_CLOSE = T0.plus(Duration.ofHours(2));
    private static final UUID PROCTOR = UUID.randomUUID();

    private static StartContext ctx(Duration extra, Duration firstSection) {
        return new StartContext(T0, ENTRY_CLOSES, HARD_CLOSE, DURATION, extra, false, firstSection, "sid-a");
    }

    private static ExamAttempt ready() {
        ExamAttempt attempt = ExamAttempt.notStarted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                T0.minus(Duration.ofDays(1)));
        attempt.markReady(T0.plus(Duration.ofMinutes(30)));
        return attempt;
    }

    private static ExamAttempt started(Instant at, Duration extra, Duration firstSection) {
        ExamAttempt attempt = ready();
        attempt.start(ctx(extra, firstSection), at);
        attempt.drainEvents();
        return attempt;
    }

    /** The PRD ATT-2 formula over the attempt's own stored inputs. */
    private static Instant formula(ExamAttempt a) {
        return DeadlinePolicy.deadline(a.startedAt(), DURATION, a.extra(), HARD_CLOSE, a.totalPaused(), a.granted());
    }

    @Test
    @DisplayName("ATT-1/ATT-2: start sets startedAt, the deadline, the first section deadline and binds the session")
    void start() {
        ExamAttempt attempt = ready();
        Instant at = T0.plus(Duration.ofMinutes(5));
        attempt.start(ctx(Duration.ofMinutes(15), Duration.ofMinutes(20)), at);

        assertThat(attempt.state()).isEqualTo(AttemptState.IN_PROGRESS);
        assertThat(attempt.deadlineAt()).isEqualTo(at.plus(Duration.ofMinutes(75)));
        assertThat(attempt.sectionDeadlineAt()).as("P1-AC9: 20 min × 1.25").isEqualTo(at.plus(Duration.ofMinutes(25)));
        assertThat(attempt.activeSessionId()).isEqualTo("sid-a");
        assertThat(attempt.drainEvents()).singleElement()
                .satisfies(e -> {
                    assertThat(e.kind()).isEqualTo(Kind.STARTED);
                    assertThat(e.deadline()).isEqualTo(attempt.deadlineAt());
                });
    }

    @Test
    @DisplayName("ATT-1: start outside [entryOpensAt, entryClosesAt] or with an expired check is refused")
    void startGuards() {
        assertThatThrownBy(() -> ready().start(ctx(Duration.ZERO, null), T0.minusSeconds(1)))
                .isInstanceOf(AttemptRuleViolation.class)
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isEqualTo(AttemptRuleViolation.Reason.OUTSIDE_ENTRY_WINDOW);
        assertThatThrownBy(() -> ready().start(ctx(Duration.ZERO, null), ENTRY_CLOSES.plusSeconds(1)))
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isEqualTo(AttemptRuleViolation.Reason.OUTSIDE_ENTRY_WINDOW);
        assertThatThrownBy(() -> ready().start(ctx(Duration.ZERO, null), T0.plus(Duration.ofMinutes(31))))
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isIn(AttemptRuleViolation.Reason.OUTSIDE_ENTRY_WINDOW, AttemptRuleViolation.Reason.CHECK_EXPIRED);

        ExamAttempt expired = ExamAttempt.notStarted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), T0);
        expired.markReady(T0.plusSeconds(10));
        assertThatThrownBy(() -> expired.start(ctx(Duration.ZERO, null), T0.plusSeconds(11)))
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isEqualTo(AttemptRuleViolation.Reason.CHECK_EXPIRED);

        ExamAttempt notReady = ExamAttempt.notStarted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), T0);
        assertThatThrownBy(() -> notReady.start(ctx(Duration.ZERO, null), T0))
                .isInstanceOf(IllegalTransitionException.class);
    }

    @Test
    @DisplayName("ATT-2, §7.1: pause freezes the timer; resume adds the paused time to the deadline and the section deadline")
    void pauseResume() {
        Instant at = T0;
        ExamAttempt attempt = started(at, Duration.ZERO, Duration.ofMinutes(20));
        Instant sectionBefore = attempt.sectionDeadlineAt();

        attempt.pause(PROCTOR, "noise", at.plus(Duration.ofMinutes(10)));
        assertThat(attempt.state()).isEqualTo(AttemptState.PAUSED_BY_PROCTOR);
        Duration paused = attempt.resume(PROCTOR, "ok", at.plus(Duration.ofMinutes(13)));

        assertThat(paused).isEqualTo(Duration.ofMinutes(3));
        assertThat(attempt.deadlineAt()).isEqualTo(at.plus(Duration.ofMinutes(63))).isEqualTo(formula(attempt));
        assertThat(attempt.sectionDeadlineAt()).isEqualTo(sectionBefore.plus(Duration.ofMinutes(3)));
        assertThat(attempt.drainEvents()).extracting(AttemptLifecycleEvent::kind).containsExactly(Kind.PAUSED, Kind.RESUMED);
    }

    @Test
    @DisplayName("ATT-2: extensions need a reason and add granted time; a capped section deadline moves with the attempt")
    void extend() {
        Instant lateStart = T0.plus(Duration.ofMinutes(25));
        ExamAttempt attempt = started(lateStart, Duration.ZERO, Duration.ofMinutes(90));
        assertThat(attempt.sectionDeadlineAt()).as("capped by the attempt deadline").isEqualTo(attempt.deadlineAt());

        assertThatThrownBy(() -> attempt.extend(Duration.ofMinutes(5), PROCTOR, " ", lateStart))
                .extracting(e -> ((AttemptRuleViolation) e).reason()).isEqualTo(AttemptRuleViolation.Reason.REASON_REQUIRED);
        attempt.extend(Duration.ofMinutes(5), PROCTOR, "network outage", lateStart.plusSeconds(60));

        assertThat(attempt.deadlineAt()).isEqualTo(formula(attempt));
        assertThat(attempt.sectionDeadlineAt()).isEqualTo(attempt.deadlineAt());
        assertThat(attempt.granted()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("ACC-4 / F24: an extra-time increase recomputes the deadline and rescales the running section; decreases are refused")
    void accommodationIncrease() {
        ExamAttempt attempt = started(T0, Duration.ZERO, Duration.ofMinutes(20));

        assertThat(attempt.applyExtraTime(Duration.ofMinutes(15), Duration.ofMinutes(20), DURATION, PROCTOR,
                T0.plus(Duration.ofMinutes(5)))).isTrue();

        assertThat(attempt.deadlineAt()).isEqualTo(T0.plus(Duration.ofMinutes(75))).isEqualTo(formula(attempt));
        assertThat(attempt.sectionDeadlineAt()).isEqualTo(T0.plus(Duration.ofMinutes(25)));
        assertThat(attempt.drainEvents()).singleElement().extracting(AttemptLifecycleEvent::kind).isEqualTo(Kind.EXTENDED);
        assertThatThrownBy(() -> attempt.applyExtraTime(Duration.ofMinutes(10), null, DURATION, PROCTOR, T0))
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isEqualTo(AttemptRuleViolation.Reason.INVALID_TIME_CHANGE);
        assertThat(attempt.applyExtraTime(Duration.ofMinutes(15), null, DURATION, PROCTOR, T0)).isFalse();
    }

    @Test
    @DisplayName("ATT-2: after any sequence of pauses, extensions and accommodation increases the deadline equals the formula")
    void incrementalEqualsFormula() {
        java.util.SplittableRandom r = new java.util.SplittableRandom(42);
        for (int run = 0; run < 200; run++) {
            Instant at = T0.plusSeconds(r.nextInt(0, 1800));
            ExamAttempt attempt = started(at, Duration.ofSeconds(r.nextInt(0, 1800)), null);
            Instant now = at;
            for (int step = 0; step < 6; step++) {
                now = now.plusSeconds(r.nextInt(1, 600));
                switch (r.nextInt(3)) {
                    case 0 -> {
                        attempt.pause(PROCTOR, "p", now);
                        now = now.plusSeconds(r.nextInt(1, 900));
                        attempt.resume(PROCTOR, "r", now);
                    }
                    case 1 -> attempt.extend(Duration.ofMinutes(r.nextInt(1, 10)), PROCTOR, "e", now);
                    default -> attempt.applyExtraTime(attempt.extra().plusSeconds(r.nextInt(0, 300)), null, DURATION,
                            PROCTOR, now);
                }
                assertThat(attempt.deadlineAt()).isEqualTo(formula(attempt));
            }
        }
    }

    @Test
    @DisplayName("ATT-5: auto-submit happens only at or after the deadline and issues a receipt")
    void autoSubmit() {
        ExamAttempt attempt = started(T0, Duration.ZERO, null);
        assertThatThrownBy(() -> attempt.autoSubmit("R-1", attempt.deadlineAt().minusSeconds(1)))
                .extracting(e -> ((AttemptRuleViolation) e).reason())
                .isEqualTo(AttemptRuleViolation.Reason.DEADLINE_NOT_REACHED);

        attempt.autoSubmit("R-1", attempt.deadlineAt());
        assertThat(attempt.state()).isEqualTo(AttemptState.AUTO_SUBMITTED);
        assertThat(attempt.receiptId()).isEqualTo("R-1");
        assertThat(attempt.drainEvents()).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Kind.AUTO_SUBMITTED);
            assertThat(e.deadline()).isNull();
        });
        assertThatThrownBy(() -> attempt.submit("R-2", attempt.deadlineAt())).isInstanceOf(IllegalTransitionException.class);
    }

    @Test
    @DisplayName("ATT-3: leaving a section locks it and opens the next with its own scaled timer; the last cannot be left")
    void sections() {
        ExamAttempt attempt = started(T0, Duration.ofMinutes(30), Duration.ofMinutes(10));
        Instant now = T0.plus(Duration.ofMinutes(4));

        attempt.advanceSection(3, Duration.ofMinutes(20), DURATION, now);
        assertThat(attempt.currentSection()).isEqualTo(2);
        assertThat(attempt.sectionDeadlineAt()).as("20 min × 1.5, no carry-over").isEqualTo(now.plus(Duration.ofMinutes(30)));

        attempt.advanceSection(3, null, DURATION, now);
        assertThat(attempt.sectionDeadlineAt()).isNull();
        assertThatThrownBy(() -> attempt.advanceSection(3, null, DURATION, now))
                .extracting(e -> ((AttemptRuleViolation) e).reason()).isEqualTo(AttemptRuleViolation.Reason.SECTION_LOCKED);
    }

    @Test
    @DisplayName("ATT-3: when the final section's timer ends before the deadline, the attempt is auto-submitted")
    void finalSectionTimeUp() {
        ExamAttempt attempt = started(T0, Duration.ZERO, Duration.ofMinutes(10));
        assertThatThrownBy(() -> attempt.finishFinalSection(1, "R", T0.plus(Duration.ofMinutes(9))))
                .isInstanceOf(AttemptRuleViolation.class);
        attempt.finishFinalSection(1, "R", T0.plus(Duration.ofMinutes(10)));
        assertThat(attempt.state()).isEqualTo(AttemptState.AUTO_SUBMITTED);
        assertThat(attempt.drainEvents()).singleElement().extracting(AttemptLifecycleEvent::reason)
                .isEqualTo("FINAL_SECTION_TIME_UP");
    }

    @Test
    @DisplayName("AUTH-6: binding a different session is reported as a takeover; the same session is not")
    void bindSession() {
        ExamAttempt attempt = started(T0, Duration.ZERO, null);
        assertThat(attempt.bindSession("sid-a", T0.plusSeconds(5))).isFalse();
        assertThat(attempt.bindSession("sid-b", T0.plusSeconds(90))).isTrue();
        assertThat(attempt.activeSessionId()).isEqualTo("sid-b");
    }

    @Test
    @DisplayName("§7.1: terminate needs a reason, works from IN_PROGRESS or PAUSED, and ends the attempt")
    void terminate() {
        ExamAttempt attempt = started(T0, Duration.ZERO, null);
        attempt.pause(PROCTOR, "p", T0.plusSeconds(60));
        assertThatThrownBy(() -> attempt.terminate(PROCTOR, "", "R", T0.plusSeconds(61)))
                .isInstanceOf(AttemptRuleViolation.class);
        attempt.terminate(PROCTOR, "impersonation", "R", T0.plusSeconds(61));
        assertThat(attempt.state()).isEqualTo(AttemptState.TERMINATED);
        assertThat(attempt.pausedAt()).isNull();
        assertThat(attempt.terminatedReason()).isEqualTo("impersonation");
    }
}
