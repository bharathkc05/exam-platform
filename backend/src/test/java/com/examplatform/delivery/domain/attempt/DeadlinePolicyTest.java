package com.examplatform.delivery.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.SplittableRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

/**
 * CLAUDE.md §7: property-based checks of the PRD ATT-2/ATT-3 time rules over seeded random inputs (each repetition
 * draws 500 cases from its own seed, so failures reproduce).
 */
class DeadlinePolicyTest {

    private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");

    private record Case(Instant startedAt, Duration duration, Duration extra, Instant hardCloseAt, Duration paused,
                        Duration granted) {
        Instant deadline() {
            return DeadlinePolicy.deadline(startedAt, duration, extra, hardCloseAt, paused, granted);
        }
    }

    private static Case draw(SplittableRandom r) {
        Duration duration = Duration.ofMinutes(r.nextInt(1, 240));
        Instant startedAt = T0.plusSeconds(r.nextInt(0, 3 * 3600));
        Instant hardCloseAt = T0.plus(duration).plusSeconds(r.nextInt(0, 6 * 3600));
        Duration extra = Duration.ofSeconds(r.nextLong(0, duration.toSeconds() + 1)); // ACC-1: at most +100 %
        return new Case(startedAt, duration, extra, hardCloseAt, Duration.ofSeconds(r.nextInt(0, 3600)),
                Duration.ofSeconds(r.nextInt(0, 3600)));
    }

    @RepeatedTest(10)
    @DisplayName("ATT-2: the deadline never exceeds startedAt + duration + extra, nor hardCloseAt + extra, before pauses and grants")
    void boundedByDurationAndHardClose(RepetitionInfo info) {
        SplittableRandom r = new SplittableRandom(info.getCurrentRepetition());
        for (int i = 0; i < 500; i++) {
            Case c = draw(r);
            Instant base = c.deadline().minus(c.paused()).minus(c.granted());
            assertThat(base).isBeforeOrEqualTo(c.startedAt().plus(c.duration()).plus(c.extra()));
            assertThat(base).isBeforeOrEqualTo(c.hardCloseAt().plus(c.extra()));
            assertThat(base).isIn(c.startedAt().plus(c.duration()).plus(c.extra()), c.hardCloseAt().plus(c.extra()));
        }
    }

    @RepeatedTest(10)
    @DisplayName("ATT-2: paused, granted and extra time each shift the deadline by exactly their amount (linearity)")
    void linearInPausedGrantedExtra(RepetitionInfo info) {
        SplittableRandom r = new SplittableRandom(1_000 + info.getCurrentRepetition());
        for (int i = 0; i < 500; i++) {
            Case c = draw(r);
            Duration delta = Duration.ofSeconds(r.nextInt(1, 1800));
            assertThat(new Case(c.startedAt(), c.duration(), c.extra(), c.hardCloseAt(), c.paused().plus(delta),
                    c.granted()).deadline()).isEqualTo(c.deadline().plus(delta));
            assertThat(new Case(c.startedAt(), c.duration(), c.extra(), c.hardCloseAt(), c.paused(),
                    c.granted().plus(delta)).deadline()).isEqualTo(c.deadline().plus(delta));
            assertThat(new Case(c.startedAt(), c.duration(), c.extra().plus(delta), c.hardCloseAt(), c.paused(),
                    c.granted()).deadline()).isEqualTo(c.deadline().plus(delta));
        }
    }

    @RepeatedTest(10)
    @DisplayName("ATT-3: a section deadline is never after the attempt deadline and never shorter than the configured section")
    void sectionDeadlineBounds(RepetitionInfo info) {
        SplittableRandom r = new SplittableRandom(2_000 + info.getCurrentRepetition());
        for (int i = 0; i < 500; i++) {
            Case c = draw(r);
            Instant now = c.startedAt().plusSeconds(r.nextInt(0, (int) c.duration().toSeconds()));
            Duration section = Duration.ofSeconds(r.nextInt(60, (int) c.duration().toSeconds() + 61));
            Instant sectionDeadline = DeadlinePolicy.sectionDeadline(now, section, c.duration(), c.extra(), c.deadline());
            assertThat(sectionDeadline).isBeforeOrEqualTo(c.deadline());
            if (sectionDeadline.isBefore(c.deadline())) {
                assertThat(Duration.between(now, sectionDeadline)).isGreaterThanOrEqualTo(section);
            }
        }
    }

    @Test
    @DisplayName("P1-AC9 / ACC-2: +25 % extra time scales a 20-minute section to exactly 25 minutes")
    void accommodationFactor() {
        Duration duration = Duration.ofMinutes(60);
        assertThat(DeadlinePolicy.scaledSection(Duration.ofMinutes(20), duration, Duration.ofMinutes(15)))
                .isEqualTo(Duration.ofMinutes(25));
        assertThat(DeadlinePolicy.scaledSection(Duration.ofMinutes(20), duration, Duration.ZERO))
                .isEqualTo(Duration.ofMinutes(20));
        assertThat(DeadlinePolicy.scaledSection(Duration.ofSeconds(7), Duration.ofSeconds(3), Duration.ofSeconds(1)))
                .as("rounded up in the candidate's favour").isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("ATT-2: an early hard close caps the deadline (late starter), still extended by extra time")
    void hardCloseCapsLateStarters() {
        Instant hardClose = T0.plus(Duration.ofMinutes(90));
        Instant late = T0.plus(Duration.ofMinutes(60));
        assertThat(DeadlinePolicy.deadline(late, Duration.ofMinutes(60), Duration.ZERO, hardClose, Duration.ZERO,
                Duration.ZERO)).isEqualTo(hardClose);
        assertThat(DeadlinePolicy.deadline(late, Duration.ofMinutes(60), Duration.ofMinutes(15), hardClose,
                Duration.ZERO, Duration.ZERO)).isEqualTo(hardClose.plus(Duration.ofMinutes(15)));
    }

    @Test
    @DisplayName("SAV-5: the grace window is inclusive at deadline + 5 s")
    void grace() {
        assertThat(DeadlinePolicy.withinGrace(T0.plusSeconds(5), T0)).isTrue();
        assertThat(DeadlinePolicy.withinGrace(T0.plusSeconds(5).plusMillis(1), T0)).isFalse();
    }
}
