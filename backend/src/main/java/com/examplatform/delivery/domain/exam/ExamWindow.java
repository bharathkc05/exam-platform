package com.examplatform.delivery.domain.exam;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * When candidates may start and must finish (PRD EXM-1, EXM-3). All instants are UTC.
 *
 * @param entryOpensAt  T0: earliest start
 * @param entryClosesAt latest start
 * @param hardCloseAt   window end (extended per candidate by accommodation extra time, PRD ACC-2)
 */
@Embeddable
public record ExamWindow(
        @Column(name = "entry_opens_at", nullable = false) Instant entryOpensAt,
        @Column(name = "entry_closes_at", nullable = false) Instant entryClosesAt,
        @Column(name = "hard_close_at", nullable = false) Instant hardCloseAt,
        @Column(name = "duration_seconds", nullable = false) int durationSeconds) {

    public static final int MAX_DURATION_SECONDS = 24 * 3600;

    public Duration duration() {
        return Duration.ofSeconds(durationSeconds);
    }

    /** PRD EXM-3 ordering and length rules; independent of the current time. */
    public List<String> violations() {
        List<String> problems = new ArrayList<>();
        if (entryOpensAt == null || entryClosesAt == null || hardCloseAt == null) {
            problems.add("entryOpensAt, entryClosesAt and hardCloseAt are required");
            return problems;
        }
        if (durationSeconds <= 0 || durationSeconds > MAX_DURATION_SECONDS) {
            problems.add("duration must be between 1 minute and 24 hours");
        }
        if (!entryOpensAt.isBefore(entryClosesAt)) {
            problems.add("entryOpensAt must be before entryClosesAt");
        }
        if (entryClosesAt.isAfter(hardCloseAt)) {
            problems.add("entryClosesAt must not be after hardCloseAt");
        }
        if (Duration.between(entryOpensAt, hardCloseAt).compareTo(Duration.ofSeconds(durationSeconds)) < 0) {
            problems.add("hardCloseAt - entryOpensAt must be at least the duration");
        }
        return problems;
    }

    /** PRD SNP-1: snapshot generation starts {@code leadMinutes} before T0. */
    public Instant snapshotsStartAt(int leadMinutes) {
        return entryOpensAt.minus(Duration.ofMinutes(leadMinutes));
    }
}
