package com.examplatform.assessment.domain.grading;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * Full-match regex evaluation with a hard time budget (PRD GRD-2: 50 ms per match; ARCHITECTURE §3.2).
 * {@code java.util.regex} cannot be interrupted, so the input is wrapped in a {@link CharSequence} whose
 * {@code charAt} checks a deadline and aborts the match: catastrophic backtracking reads characters constantly,
 * so it is stopped promptly. Pure; measures elapsed time with the monotonic {@link System#nanoTime()}.
 */
public final class TimeBoundedRegex {

    public static final Duration GRADING_BUDGET = Duration.ofMillis(50);

    public enum Outcome {
        MATCH,
        NO_MATCH,
        /** The budget was exhausted; graders treat this as not matched and log it (PRD GRD-2). */
        TIMEOUT
    }

    private TimeBoundedRegex() {
    }

    /** Matches {@code input} against the whole {@code pattern} (implicitly anchored) within {@code budget}. */
    public static Outcome fullMatch(Pattern pattern, CharSequence input, Duration budget) {
        long deadline = System.nanoTime() + budget.toNanos();
        try {
            return pattern.matcher(new DeadlineCharSequence(input, deadline)).matches() ? Outcome.MATCH : Outcome.NO_MATCH;
        } catch (DeadlineExceeded e) {
            return Outcome.TIMEOUT;
        }
    }

    private static final class DeadlineExceeded extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DeadlineExceeded() {
            super(null, null, false, false);
        }
    }

    private static final class DeadlineCharSequence implements CharSequence {

        private static final int CHECK_EVERY = 256;
        private final CharSequence delegate;
        private final long deadline;
        private int reads;

        DeadlineCharSequence(CharSequence delegate, long deadline) {
            this.delegate = delegate;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if (++reads % CHECK_EVERY == 0 && System.nanoTime() - deadline > 0) {
                throw new DeadlineExceeded();
            }
            return delegate.charAt(index);
        }

        @Override
        public int length() {
            return delegate.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new DeadlineCharSequence(delegate.subSequence(start, end), deadline);
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
