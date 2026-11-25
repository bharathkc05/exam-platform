package com.examplatform.delivery.domain.exam;

import java.time.Duration;

/**
 * Per-candidate, per-exam accommodation (PRD ACC-1): extra time (at most +100 % of the duration) and
 * accessibility mode, which disables the spotlight (PRD SPT-2, ACC-3).
 */
public record Accommodation(int extraSeconds, boolean accessibilityMode, String notes) {

    public static final int MAX_NOTES = 2_000;

    public Accommodation {
        if (extraSeconds < 0) {
            throw new ExamRuleViolation("extra time must not be negative");
        }
        notes = notes == null || notes.isBlank() ? null : notes.strip();
        if (notes != null && notes.length() > MAX_NOTES) {
            throw new ExamRuleViolation("notes are at most " + MAX_NOTES + " characters");
        }
    }

    public static Accommodation none() {
        return new Accommodation(0, false, null);
    }

    /** PRD USR-4: profile defaults pre-fill the per-exam accommodation. */
    public static Accommodation fromDefaults(int extraTimePct, boolean accessibilityMode, Duration examDuration) {
        long extra = examDuration.toSeconds() * Math.clamp(extraTimePct, 0, 100) / 100;
        return new Accommodation(Math.toIntExact(extra), accessibilityMode, null);
    }

    /** PRD ACC-1: +100 % at most. */
    public void requireWithin(Duration examDuration) {
        if (extraSeconds > examDuration.toSeconds()) {
            throw new ExamRuleViolation("extra time is at most +100% of the exam duration");
        }
    }

    /**
     * PRD ACC-4: once the candidate's attempt has started, only extra-time increases are allowed.
     *
     * @throws ExamRuleViolation for any other change after start
     */
    public void requireAllowedChange(Accommodation previous, boolean attemptStarted) {
        if (!attemptStarted) {
            return;
        }
        if (extraSeconds < previous.extraSeconds() || accessibilityMode != previous.accessibilityMode()) {
            throw new ExamRuleViolation("after the attempt has started only extra-time increases are allowed");
        }
    }

    /** PRD ACC-2: section durations scale by the same factor as the attempt duration. */
    public double timeFactor(Duration examDuration) {
        return 1.0 + (double) extraSeconds / examDuration.toSeconds();
    }
}
