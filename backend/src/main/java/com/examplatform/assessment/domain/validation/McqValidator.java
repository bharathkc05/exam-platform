package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.api.SelectionMode;
import com.examplatform.assessment.domain.question.McqPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** PRD QB-2/QB-3: 2–10 options, unique stable IDs, no duplicate text, correct-answer cardinality per mode. */
public final class McqValidator implements QuestionValidator<McqPayload> {

    public static final int MIN_OPTIONS = 2;
    public static final int MAX_OPTIONS = 10;
    public static final int MAX_OPTION_TEXT = 2_000;
    public static final Pattern OPTION_ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    @Override
    public List<ValidationResult.Violation> validate(McqPayload payload) {
        List<ValidationResult.Violation> violations = new ArrayList<>();
        List<McqPayload.McqOption> options = payload.options();
        if (options.size() < MIN_OPTIONS || options.size() > MAX_OPTIONS) {
            violations.add(new ValidationResult.Violation("options",
                    "An MCQ needs " + MIN_OPTIONS + " to " + MAX_OPTIONS + " options"));
        }
        Set<String> ids = new HashSet<>();
        Map<String, Integer> texts = new HashMap<>();
        for (int i = 0; i < options.size(); i++) {
            McqPayload.McqOption option = options.get(i);
            String path = "options[" + i + "]";
            if (option.id() == null || !OPTION_ID.matcher(option.id()).matches()) {
                violations.add(new ValidationResult.Violation(path + ".id", "Option IDs are 1-32 characters of [A-Za-z0-9_-]"));
            } else if (!ids.add(option.id())) {
                violations.add(new ValidationResult.Violation(path + ".id", "Duplicate option ID '" + option.id() + "'"));
            }
            if (option.text() == null || option.text().isBlank()) {
                violations.add(new ValidationResult.Violation(path + ".text", "Option text is required"));
                continue;
            }
            if (option.text().length() > MAX_OPTION_TEXT) {
                violations.add(new ValidationResult.Violation(path + ".text",
                        "Option text is longer than " + MAX_OPTION_TEXT + " characters"));
            }
            String normalized = option.text().strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            Integer earlier = texts.putIfAbsent(normalized, i);
            if (earlier != null) {
                violations.add(new ValidationResult.Violation(path + ".text", "Same text as option " + (earlier + 1)));
            }
        }
        long correct = options.stream().filter(McqPayload.McqOption::correct).count();
        if (payload.mode() == SelectionMode.SINGLE && correct != 1) {
            violations.add(new ValidationResult.Violation("options", "MCQ_SINGLE needs exactly one correct option"));
        }
        if (payload.mode() == SelectionMode.MULTI && correct < 1) {
            violations.add(new ValidationResult.Violation("options", "MCQ_MULTI needs at least one correct option"));
        }
        return violations;
    }
}
