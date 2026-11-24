package com.examplatform.assessment.domain.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.MatchMode;
import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.question.QuestionPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ValidatorRegistryTest {

    private final ValidatorRegistry registry = ValidatorRegistry.standard();

    private static QuestionContent content(QuestionPayload payload) {
        return new QuestionContent("What is 2 + 2?", Difficulty.EASY, List.of("Arithmetic", " arithmetic "),
                new BigDecimal("2"), payload);
    }

    private static McqPayload.McqOption option(String id, String text, boolean correct) {
        return new McqPayload.McqOption(id, text, correct);
    }

    private List<String> paths(QuestionPayload payload) {
        return registry.validate(content(payload)).violations().stream().map(ValidationResult.Violation::path).toList();
    }

    @Test
    @DisplayName("QB-1: tags are normalized and de-duplicated; a valid MCQ_SINGLE passes")
    void validSingleChoice() {
        McqPayload payload = new McqPayload(SelectionMode.SINGLE,
                List.of(option("a", "3", false), option("b", "4", true)));
        assertThat(content(payload).tags()).containsExactly("arithmetic");
        assertThat(registry.validate(content(payload)).valid()).isTrue();
    }

    @Test
    @DisplayName("QB-2/QB-3: MCQ needs 2-10 options, unique IDs, distinct texts and the right correct count")
    void mcqRules() {
        assertThat(paths(new McqPayload(SelectionMode.SINGLE, List.of(option("a", "4", true)))))
                .contains("payload.options");
        assertThat(paths(new McqPayload(SelectionMode.SINGLE, IntStream.range(0, 11)
                .mapToObj(i -> option("o" + i, "opt " + i, i == 0)).toList()))).contains("payload.options");
        assertThat(paths(new McqPayload(SelectionMode.SINGLE,
                List.of(option("a", "4", true), option("a", "5", false))))).contains("payload.options[1].id");
        assertThat(paths(new McqPayload(SelectionMode.SINGLE,
                List.of(option("a", "Four", true), option("b", "  four ", false))))).contains("payload.options[1].text");
        assertThat(paths(new McqPayload(SelectionMode.SINGLE,
                List.of(option("a", "4", true), option("b", "5", true))))).contains("payload.options");
        assertThat(paths(new McqPayload(SelectionMode.MULTI,
                List.of(option("a", "4", false), option("b", "5", false))))).contains("payload.options");
        assertThat(paths(new McqPayload(SelectionMode.MULTI,
                List.of(option("a", "4", true), option("b", "5", true))))).isEmpty();
        assertThat(paths(new McqPayload(SelectionMode.SINGLE,
                List.of(option("bad id!", "4", true), option("b", " ", false)))))
                .contains("payload.options[0].id", "payload.options[1].text");
    }

    @Test
    @DisplayName("QB-2: TRUE_FALSE needs only its boolean key")
    void trueFalse() {
        assertThat(registry.validate(content(new TrueFalsePayload(false))).valid()).isTrue();
    }

    @Test
    @DisplayName("QB-2/QB-3: FILL_BLANK needs 1-5 blanks with accepted answers; REGEX answers must be safe")
    void fillBlankRules() {
        FibPayload.FibBlank exact = new FibPayload.FibBlank(List.of("Delhi"), MatchMode.EXACT, true, true);
        assertThat(paths(new FibPayload(List.of(exact)))).isEmpty();
        assertThat(paths(new FibPayload(List.of()))).contains("payload.blanks");
        assertThat(paths(new FibPayload(List.of(exact, exact, exact, exact, exact, exact)))).contains("payload.blanks");
        assertThat(paths(new FibPayload(List.of(new FibPayload.FibBlank(List.of(), MatchMode.EXACT, true, true)))))
                .contains("payload.blanks[0].accepted");
        assertThat(paths(new FibPayload(List.of(new FibPayload.FibBlank(List.of("(a+)+"), MatchMode.REGEX, true, true)))))
                .contains("payload.blanks[0].accepted[0]");
        assertThat(paths(new FibPayload(List.of(new FibPayload.FibBlank(List.of("colou?r"), MatchMode.REGEX, true, true)))))
                .isEmpty();
    }

    @Test
    @DisplayName("QB-1: stem, difficulty, marks and tag format are required")
    void commonRules() {
        QuestionContent bad = new QuestionContent(" ", null, List.of("ok", "bad<tag>"), BigDecimal.ZERO,
                new TrueFalsePayload(true));
        assertThat(registry.validate(bad).violations()).extracting(ValidationResult.Violation::path)
                .containsExactlyInAnyOrder("stem", "difficulty", "tags[1]", "defaultMarks");
    }
}
