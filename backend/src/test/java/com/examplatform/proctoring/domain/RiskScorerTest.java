package com.examplatform.proctoring.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.proctoring.domain.RiskScorer.ScoredFlag;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** CLAUDE.md §7: RiskScorer against PRD FLG-3 and REV-1. */
class RiskScorerTest {

    private static ScoredFlag flag(FlagCode code) {
        return new ScoredFlag(code, 1, false);
    }

    static Stream<Arguments> bands() {
        return Stream.of(
                Arguments.of("no flags", List.of(), 0, Band.LOW),
                Arguments.of("19 stays LOW", List.of(flag(FlagCode.TAB_SWITCH), flag(FlagCode.TAB_SWITCH),
                        flag(FlagCode.WINDOW_BLUR), flag(FlagCode.WINDOW_BLUR), flag(FlagCode.WINDOW_BLUR)), 19, Band.LOW),
                Arguments.of("20 is MEDIUM", List.of(flag(FlagCode.EXTENDED_DISPLAY_DETECTED)), 20, Band.MEDIUM),
                Arguments.of("49 is MEDIUM", List.of(flag(FlagCode.EXTENDED_DISPLAY_DETECTED), flag(FlagCode.CAMERA_ENDED),
                        flag(FlagCode.TAB_SWITCH), flag(FlagCode.TAB_SWITCH), flag(FlagCode.WINDOW_BLUR),
                        flag(FlagCode.CLIPBOARD_ATTEMPT)), 49, Band.MEDIUM),
                Arguments.of("50 is HIGH", List.of(flag(FlagCode.EXTENDED_DISPLAY_DETECTED), flag(FlagCode.CAMERA_ENDED),
                        flag(FlagCode.SCREEN_SHARE_ENDED)), 50, Band.HIGH),
                Arguments.of("informational flags weigh 0", List.of(flag(FlagCode.LATE_SYNC_REJECTED),
                        flag(FlagCode.ACCOUNT_DEACTIVATED)), 0, Band.LOW));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bands")
    @DisplayName("FLG-3: score is the sum of weights; bands LOW < 20, MEDIUM 20-49, HIGH >= 50")
    void bandBoundaries(String name, List<ScoredFlag> flags, int score, Band band) {
        RiskScorer.Assessment assessment = RiskScorer.assess(flags);
        assertThat(assessment.score()).as(name).isEqualTo(score);
        assertThat(assessment.band()).as(name).isEqualTo(band);
    }

    @Test
    @DisplayName("FLG-3: each code's contribution is capped at 3x its weight, so one noisy signal cannot dominate")
    void capPerCode() {
        List<ScoredFlag> flags = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            flags.add(flag(FlagCode.CLIPBOARD_ATTEMPT));
        }
        assertThat(RiskScorer.assess(flags).score()).isEqualTo(3);
        assertThat(RiskScorer.assess(List.of(new ScoredFlag(FlagCode.TAB_SWITCH, 9, false))).score())
                .as("a merged flag counts per occurrence, still capped").isEqualTo(15);
        assertThat(RiskScorer.assess(List.of(new ScoredFlag(FlagCode.TAB_SWITCH, 2, false))).score()).isEqualTo(10);
    }

    @Test
    @DisplayName("FLG-3: any CRITICAL flag forces HIGH regardless of the score")
    void criticalForcesHigh() {
        RiskScorer.Assessment assessment = RiskScorer.assess(List.of(flag(FlagCode.WATERMARK_TAMPERED)));
        assertThat(assessment.score()).isEqualTo(25);
        assertThat(assessment.band()).isEqualTo(Band.HIGH);
        assertThat(assessment.criticalCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("REV-6: dismissed flags are excluded from the score, including a dismissed CRITICAL")
    void dismissedExcluded() {
        RiskScorer.Assessment assessment = RiskScorer.assess(List.of(new ScoredFlag(FlagCode.WATERMARK_TAMPERED, 1, true),
                flag(FlagCode.TAB_SWITCH)));
        assertThat(assessment.score()).isEqualTo(5);
        assertThat(assessment.band()).isEqualTo(Band.LOW);
        assertThat(assessment.criticalCount()).isZero();
    }

    @Test
    @DisplayName("REV-1: a review is needed at MEDIUM or above, or on any CRITICAL flag")
    void needsReview() {
        assertThat(RiskScorer.needsReview(RiskScorer.assess(List.of(flag(FlagCode.TAB_SWITCH))))).isFalse();
        assertThat(RiskScorer.needsReview(RiskScorer.assess(List.of(flag(FlagCode.EXTENDED_DISPLAY_DETECTED))))).isTrue();
        assertThat(RiskScorer.needsReview(RiskScorer.assess(List.of(flag(FlagCode.WATERMARK_TAMPERED))))).isTrue();
    }
}
