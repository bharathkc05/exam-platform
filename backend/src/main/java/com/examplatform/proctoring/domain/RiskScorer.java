package com.examplatform.proctoring.domain;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * PRD FLG-3, pure: the risk score is the sum of flag weights (a merged flag counts once per occurrence), each code's
 * contribution capped at 3× its weight so one noisy signal cannot dominate; dismissed flags are excluded (REV-6).
 * Bands: LOW &lt; 20, MEDIUM 20–49, HIGH ≥ 50, and any CRITICAL flag forces HIGH.
 */
public final class RiskScorer {

    public static final int MEDIUM_FROM = 20;
    public static final int HIGH_FROM = 50;
    static final int CAP_MULTIPLIER = 3;

    private RiskScorer() {
    }

    public record ScoredFlag(FlagCode code, int occurrences, boolean dismissed) {
    }

    public record Assessment(int score, Band band, int criticalCount) {
    }

    public static Assessment assess(List<ScoredFlag> flags) {
        Map<FlagCode, Integer> raw = new EnumMap<>(FlagCode.class);
        int critical = 0;
        for (ScoredFlag flag : flags) {
            if (flag.dismissed()) {
                continue;
            }
            raw.merge(flag.code(), flag.code().weight() * Math.max(1, flag.occurrences()), Integer::sum);
            if (flag.code().severity() == Severity.CRITICAL) {
                critical++;
            }
        }
        int score = raw.entrySet().stream()
                .mapToInt(e -> Math.min(e.getValue(), e.getKey().weight() * CAP_MULTIPLIER))
                .sum();
        Band band = critical > 0 || score >= HIGH_FROM ? Band.HIGH : score >= MEDIUM_FROM ? Band.MEDIUM : Band.LOW;
        return new Assessment(score, band, critical);
    }

    /** PRD REV-1: a review case opens at MEDIUM or above, or on any CRITICAL flag. */
    public static boolean needsReview(Assessment assessment) {
        return assessment.band().atLeast(Band.MEDIUM) || assessment.criticalCount() > 0;
    }
}
