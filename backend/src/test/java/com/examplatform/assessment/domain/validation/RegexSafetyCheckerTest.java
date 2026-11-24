package com.examplatform.assessment.domain.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.assessment.domain.grading.TimeBoundedRegex;
import java.time.Duration;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RegexSafetyCheckerTest {

    private final RegexSafetyChecker checker = new RegexSafetyChecker();

    @ParameterizedTest
    @ValueSource(strings = {
            "[A-Za-z]+", "\\d{3}-\\d{4}", "colou?r", "(cat|dog)s?", "photo ?synthesis", "[0-9]+(\\.[0-9]{1,2})?",
            "(?i)new delhi", "H2O|water", "[a-z]{2,10}", "x\\s*=\\s*-?\\d+"
    })
    @DisplayName("QB-3: typical answer patterns are accepted")
    void acceptsTypicalPatterns(String regex) {
        assertThat(checker.check(regex)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"(a+)+", "(a*)*b", "(\\w+\\s?)+$", "(?:x+)+y", "([a-z]+)*\\d", "(a{1,}){2,}"})
    @DisplayName("QB-3 / F19: nested quantifiers are rejected statically")
    void rejectsNestedQuantifiers(String regex) {
        assertThat(checker.check(regex)).hasValueSatisfying(m -> assertThat(m).contains("nests quantifiers"));
    }

    @Test
    @DisplayName("QB-3 / F19: super-linear counted groups (slow on this JVM) are caught by the timed adversarial probes")
    void rejectsSlowCountedGroups() {
        // JDK 9+ memoizes simple greedy loops, so (a+)+ is fast on Java 21, but (.*a){12} is polynomial of degree 12.
        assertThat(checker.check("(.*a){12}")).hasValueSatisfying(m -> assertThat(m).contains("too slow"));
    }

    @Test
    @DisplayName("QB-3: back-references, invalid syntax and patterns over 200 characters are rejected")
    void rejectsOtherUnsafeOrInvalidPatterns() {
        assertThat(checker.check("(a)\\1")).hasValueSatisfying(m -> assertThat(m).contains("back-references"));
        assertThat(checker.check("(unclosed")).hasValueSatisfying(m -> assertThat(m).contains("does not compile"));
        assertThat(checker.check("a".repeat(201))).hasValueSatisfying(m -> assertThat(m).contains("200"));
        assertThat(checker.check("")).isPresent();
    }

    @Test
    @DisplayName("QB-3: an escaped backslash followed by a digit is a literal, not a back-reference")
    void escapedBackslashIsNotABackReference() {
        assertThat(checker.check("a\\\\1")).isEmpty();
    }

    @Test
    @DisplayName("GRD-2: matching is a full match (implicitly anchored) and bounded by the 50 ms budget")
    void timeBoundedFullMatch() {
        Pattern pattern = Pattern.compile("colou?r");
        assertThat(TimeBoundedRegex.fullMatch(pattern, "colour", TimeBoundedRegex.GRADING_BUDGET))
                .isEqualTo(TimeBoundedRegex.Outcome.MATCH);
        assertThat(TimeBoundedRegex.fullMatch(pattern, "the colour", TimeBoundedRegex.GRADING_BUDGET))
                .isEqualTo(TimeBoundedRegex.Outcome.NO_MATCH);

        Pattern evil = Pattern.compile("(.*a){20}");
        long start = System.nanoTime();
        assertThat(TimeBoundedRegex.fullMatch(evil, "a".repeat(40) + "!", Duration.ofMillis(50)))
                .isEqualTo(TimeBoundedRegex.Outcome.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    }
}
