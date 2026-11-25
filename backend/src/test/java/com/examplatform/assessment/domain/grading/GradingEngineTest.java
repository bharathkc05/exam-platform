package com.examplatform.assessment.domain.grading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.assessment.api.Answer;
import com.examplatform.assessment.api.Answer.FibAnswer;
import com.examplatform.assessment.api.Answer.McqAnswer;
import com.examplatform.assessment.api.Answer.TrueFalseAnswer;
import com.examplatform.assessment.api.MatchMode;
import com.examplatform.assessment.api.MultiPolicy;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.FibPayload.FibBlank;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.McqPayload.McqOption;
import com.examplatform.assessment.domain.question.QuestionPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** P1-AC10, CLAUDE.md §7: a hand-computed fixture table of at least 20 cases, including unanswered = 0. */
class GradingEngineTest {

    private static final McqPayload SINGLE = new McqPayload(SelectionMode.SINGLE, List.of(
            new McqOption("a", "A", true), new McqOption("b", "B", false), new McqOption("c", "C", false)));
    /** Correct: a, c, d (3 of 5). */
    private static final McqPayload MULTI = new McqPayload(SelectionMode.MULTI, List.of(
            new McqOption("a", "A", true), new McqOption("b", "B", false), new McqOption("c", "C", true),
            new McqOption("d", "D", true), new McqOption("e", "E", false)));
    private static final TrueFalsePayload TRUE = new TrueFalsePayload(true);
    /** Blank 1: "Paris" case-insensitive; blank 2: regex \d{4}; blank 3: exact "H2O" with whitespace collapsed. */
    private static final FibPayload FIB = new FibPayload(List.of(
            new FibBlank(List.of("Paris"), MatchMode.CASE_INSENSITIVE, true, true),
            new FibBlank(List.of("\\d{4}"), MatchMode.REGEX, true, true),
            new FibBlank(List.of("H2O", "water"), MatchMode.EXACT, true, true)));

    private static ScoringRuleDto rule(String marks, String negative, MultiPolicy policy) {
        return new ScoringRuleDto(new BigDecimal(marks), new BigDecimal(negative), policy);
    }

    private static McqAnswer pick(String... ids) {
        return new McqAnswer(Set.of(ids));
    }

    private static FibAnswer fill(String... values) {
        return new FibAnswer(Arrays.asList(values));
    }

    static Stream<Arguments> fixtures() {
        ScoringRuleDto plain = rule("4", "1", null);
        ScoringRuleDto allOrNothing = rule("6", "2", MultiPolicy.ALL_OR_NOTHING);
        ScoringRuleDto partial = rule("6", "2", MultiPolicy.PARTIAL);
        ScoringRuleDto fib = rule("3", "1", null);
        ScoringRuleDto fibNoNegative = rule("3", "0", null);
        List<Arguments> cases = new ArrayList<>(List.of(
                // MCQ_SINGLE
                Arguments.of("01 single correct", SINGLE, pick("a"), plain, "4.00"),
                Arguments.of("02 single wrong → −negative", SINGLE, pick("b"), plain, "-1.00"),
                Arguments.of("03 single unanswered → 0", SINGLE, null, plain, "0.00"),
                Arguments.of("04 single cleared selection → 0", SINGLE, pick(), plain, "0.00"),
                Arguments.of("05 single without negative marks", SINGLE, pick("c"), rule("4", "0", null), "0.00"),
                // TRUE_FALSE
                Arguments.of("06 true/false correct", TRUE, new TrueFalseAnswer(true), plain, "4.00"),
                Arguments.of("07 true/false wrong", TRUE, new TrueFalseAnswer(false), plain, "-1.00"),
                Arguments.of("08 true/false unanswered", TRUE, null, plain, "0.00"),
                // MCQ_MULTI, ALL_OR_NOTHING
                Arguments.of("09 multi AON exact set", MULTI, pick("a", "c", "d"), allOrNothing, "6.00"),
                Arguments.of("10 multi AON subset → −negative", MULTI, pick("a", "c"), allOrNothing, "-2.00"),
                Arguments.of("11 multi AON superset → −negative", MULTI, pick("a", "b", "c", "d"), allOrNothing, "-2.00"),
                Arguments.of("12 multi AON unanswered → 0", MULTI, pick(), allOrNothing, "0.00"),
                // MCQ_MULTI, PARTIAL: marks × correctSelected/totalCorrect, 0 if any incorrect, never negative
                Arguments.of("13 multi PARTIAL all correct", MULTI, pick("a", "c", "d"), partial, "6.00"),
                Arguments.of("14 multi PARTIAL 2 of 3", MULTI, pick("a", "d"), partial, "4.00"),
                Arguments.of("15 multi PARTIAL 1 of 3", MULTI, pick("c"), partial, "2.00"),
                Arguments.of("16 multi PARTIAL with an incorrect option → 0", MULTI, pick("a", "c", "e"), partial, "0.00"),
                Arguments.of("17 multi PARTIAL only incorrect → 0, not negative", MULTI, pick("b"), partial, "0.00"),
                Arguments.of("18 multi PARTIAL unanswered → 0", MULTI, null, partial, "0.00"),
                // FILL_BLANK: marks × matched/total; negative only when all wrong and at least one answered
                Arguments.of("19 fib all three match (case, regex, collapsed whitespace)", FIB,
                        fill("  paris ", "1969", "H2O"), fib, "3.00"),
                Arguments.of("20 fib 2 of 3", FIB, fill("Paris", "19x9", "water"), fib, "2.00"),
                Arguments.of("21 fib 1 of 3, others blank", FIB, fill("", "2024", ""), fib, "1.00"),
                Arguments.of("22 fib all answered and all wrong → −negative", FIB, fill("Rome", "abc", "h2o"), fib, "-1.00"),
                Arguments.of("23 fib all blank → 0", FIB, fill("", " ", ""), fib, "0.00"),
                Arguments.of("24 fib unanswered (null) → 0", FIB, null, fib, "0.00"),
                Arguments.of("25 fib all wrong without negative marks → 0", FIB, fill("x", "y", "z"), fibNoNegative, "0.00"),
                Arguments.of("26 fib exact is case-sensitive", FIB, fill("Paris", "2000", "WATER"), fib, "2.00"),
                Arguments.of("27 fib regex is anchored to the whole answer", FIB, fill("Paris", "year 1999", "H2O"), fib, "2.00")));
        cases.add(Arguments.of("28 fib 1 of 3 rounds to two decimals", FIB, fill("paris", "", ""), rule("1", "0", null), "0.33"));
        return cases.stream();
    }

    private final GradingEngine engine = new GradingEngine(note -> { });

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    @DisplayName("P1-AC10 / GRD-2 / PAP-3: hand-computed grading fixtures")
    void fixtureTable(String name, QuestionPayload payload, Answer answer, ScoringRuleDto rule, String expected) {
        GradeResult result = engine.grade(payload, answer, rule);
        assertThat(result.awarded()).as(name).isEqualByComparingTo(expected);
        assertThat(result.max()).isEqualByComparingTo(rule.marks());
    }

    @Test
    @DisplayName("P1-AC10: the table has at least 20 cases")
    void tableSize() {
        assertThat(fixtures().count()).isGreaterThanOrEqualTo(20);
    }

    @Test
    @DisplayName("GRD-5: explanations describe the outcome without revealing the key")
    void explanations() {
        assertThat(engine.grade(FIB, fill("Paris", "x", ""), rule("3", "0", null)).explanation()).isEqualTo("1/3 blanks matched");
        assertThat(engine.grade(MULTI, pick("a", "d"), rule("6", "0", MultiPolicy.PARTIAL)).explanation())
                .isEqualTo("2/3 correct options selected");
        assertThat(engine.grade(SINGLE, null, rule("1", "0", null)).explanation()).isEqualTo("Not answered");
    }

    @Test
    @DisplayName("GRD-2 / F19: a catastrophic regex times out at 50 ms, counts as not matched and is reported")
    void regexTimeout() {
        List<String> notes = new ArrayList<>();
        GradingEngine reporting = new GradingEngine(notes::add);
        FibPayload evil = new FibPayload(List.of(new FibBlank(List.of("(.*a){12}"), MatchMode.REGEX, true, true)));

        long start = System.nanoTime();
        GradeResult result = reporting.grade(evil, fill("a".repeat(40) + "b"), rule("2", "0", null));

        assertThat(result.awarded()).isEqualByComparingTo("0");
        assertThat(result.explanation()).contains("timed out");
        assertThat(notes).containsExactly("blank 1");
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(1_000);
    }

    @Test
    @DisplayName("GRD-1: an answer of the wrong kind is a data error, not a score")
    void mismatch() {
        assertThatThrownBy(() -> engine.grade(TRUE, pick("a"), rule("1", "0", null)))
                .isInstanceOf(GradingEngine.AnswerTypeMismatchException.class);
    }
}
