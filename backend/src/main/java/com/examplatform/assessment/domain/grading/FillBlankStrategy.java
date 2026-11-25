package com.examplatform.assessment.domain.grading;

import com.examplatform.assessment.api.Answer.FibAnswer;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.domain.question.FibPayload;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * FILL_BLANK per PRD GRD-2: each blank is normalized per its settings and matched against any accepted answer.
 * Score = marks × matched/total; negative marks only if every blank is wrong and at least one was answered. Regex
 * matching is capped at 50 ms; a timeout counts as not matched and is reported.
 */
final class FillBlankStrategy implements GradingStrategy<FibPayload, FibAnswer> {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final Consumer<String> timeoutLog;

    FillBlankStrategy(Consumer<String> timeoutLog) {
        this.timeoutLog = timeoutLog;
    }

    @Override
    public GradeResult grade(FibPayload payload, FibAnswer answer, ScoringRuleDto rule) {
        int total = payload.blanks().size();
        int matched = 0;
        int answered = 0;
        boolean timedOut = false;
        for (int i = 0; i < total; i++) {
            String raw = i < answer.values().size() ? answer.values().get(i) : "";
            if (raw == null || raw.isBlank()) {
                continue;
            }
            answered++;
            FibPayload.FibBlank blank = payload.blanks().get(i);
            String value = normalize(raw, blank);
            Match match = matches(blank, value);
            if (match == Match.YES) {
                matched++;
            } else if (match == Match.TIMEOUT) {
                timedOut = true;
                timeoutLog.accept("blank " + (i + 1));
            }
        }
        String explanation = matched + "/" + total + " blanks matched" + (timedOut ? " (a pattern check timed out)" : "");
        if (answered == 0) {
            return GradeResult.unanswered(rule.marks());
        }
        if (matched == 0) {
            return new GradeResult(rule.negativeMarks().negate(), rule.marks(), explanation);
        }
        BigDecimal awarded = rule.marks().multiply(BigDecimal.valueOf(matched))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        return new GradeResult(awarded, rule.marks(), explanation);
    }

    private enum Match { YES, NO, TIMEOUT }

    private static Match matches(FibPayload.FibBlank blank, String value) {
        boolean timeout = false;
        for (String accepted : blank.accepted()) {
            switch (blank.mode()) {
                case EXACT -> {
                    if (value.equals(normalize(accepted, blank))) {
                        return Match.YES;
                    }
                }
                case CASE_INSENSITIVE -> {
                    if (value.toLowerCase(Locale.ROOT).equals(normalize(accepted, blank).toLowerCase(Locale.ROOT))) {
                        return Match.YES;
                    }
                }
                case REGEX -> {
                    switch (TimeBoundedRegex.fullMatch(Pattern.compile(accepted), value, TimeBoundedRegex.GRADING_BUDGET)) {
                        case MATCH -> {
                            return Match.YES;
                        }
                        case TIMEOUT -> timeout = true;
                        case NO_MATCH -> {
                        }
                    }
                }
            }
        }
        return timeout ? Match.TIMEOUT : Match.NO;
    }

    static String normalize(String value, FibPayload.FibBlank blank) {
        String result = value;
        if (blank.trimWhitespace()) {
            result = result.strip();
        }
        if (blank.collapseWhitespace()) {
            result = WHITESPACE.matcher(result).replaceAll(" ");
        }
        return result;
    }
}
