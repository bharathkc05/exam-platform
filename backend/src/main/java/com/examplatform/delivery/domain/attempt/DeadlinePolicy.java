package com.examplatform.delivery.domain.attempt;

import java.time.Duration;
import java.time.Instant;

/**
 * Server-authoritative time rules (PRD ATT-2, ATT-3, ACC-2, SAV-5; invariant 1). Pure functions, no framework.
 */
public final class DeadlinePolicy {

    /** PRD SAV-5, F17, F18: saves received up to this long after a deadline are still accepted. */
    public static final Duration SAVE_GRACE = Duration.ofSeconds(5);

    private DeadlinePolicy() {
    }

    /**
     * PRD ATT-2: {@code min(startedAt + duration + extra, hardCloseAt + extra) + totalPaused + granted}.
     * Extra, paused and granted time each shift both terms of the minimum equally, so the deadline is linear in
     * each of them; {@link ExamAttempt} relies on that to apply pauses, extensions and accommodation changes as
     * exact increments.
     */
    public static Instant deadline(Instant startedAt, Duration duration, Duration extra, Instant hardCloseAt,
                                   Duration totalPaused, Duration granted) {
        Instant byDuration = startedAt.plus(duration).plus(extra);
        Instant byHardClose = hardCloseAt.plus(extra);
        Instant base = byDuration.isBefore(byHardClose) ? byDuration : byHardClose;
        return base.plus(totalPaused).plus(granted);
    }

    /**
     * PRD ATT-3 / ACC-2: {@code min(now + sectionDuration × factor, attemptDeadline)} with
     * {@code factor = (duration + extra) / duration}.
     */
    public static Instant sectionDeadline(Instant now, Duration sectionDuration, Duration duration, Duration extra,
                                          Instant attemptDeadline) {
        Instant scaled = now.plus(scaledSection(sectionDuration, duration, extra));
        return scaled.isBefore(attemptDeadline) ? scaled : attemptDeadline;
    }

    /** A section's length after the accommodation factor (PRD ACC-2), rounded up to whole seconds. */
    public static Duration scaledSection(Duration sectionDuration, Duration duration, Duration extra) {
        long base = duration.toSeconds();
        if (base <= 0) {
            throw new IllegalArgumentException("duration must be positive");
        }
        long numerator = sectionDuration.toSeconds() * (base + extra.toSeconds());
        return Duration.ofSeconds((numerator + base - 1) / base);
    }

    /** PRD SAV-5: whether something received at {@code receivedAt} is within the grace of {@code deadline}. */
    public static boolean withinGrace(Instant receivedAt, Instant deadline) {
        return !receivedAt.isAfter(deadline.plus(SAVE_GRACE));
    }
}
