package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Validates question content (PRD QB-1, QB-3): common rules (stem, difficulty, tags, marks) plus the payload's own
 * validator, selected by an exhaustive switch over the sealed payload type, so adding a payload type without a
 * validator does not compile.
 */
public final class ValidatorRegistry {

    public static final int MAX_STEM_LENGTH = 20_000;
    public static final int MAX_TAGS = 20;
    public static final BigDecimal MAX_DEFAULT_MARKS = new BigDecimal("1000");
    private static final Pattern TAG = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _.+#-]{0,39}");

    private final McqValidator mcq;
    private final TrueFalseValidator trueFalse;
    private final FibValidator fib;

    public ValidatorRegistry(McqValidator mcq, TrueFalseValidator trueFalse, FibValidator fib) {
        this.mcq = mcq;
        this.trueFalse = trueFalse;
        this.fib = fib;
    }

    /** The production configuration. */
    public static ValidatorRegistry standard() {
        return new ValidatorRegistry(new McqValidator(), new TrueFalseValidator(), new FibValidator(new RegexSafetyChecker()));
    }

    public ValidationResult validate(QuestionContent content) {
        ValidationResult.Builder result = new ValidationResult.Builder();
        if (content.stem() == null || content.stem().isBlank()) {
            result.add("stem", "Stem is required");
        } else if (content.stem().length() > MAX_STEM_LENGTH) {
            result.add("stem", "Stem is longer than " + MAX_STEM_LENGTH + " characters");
        }
        if (content.difficulty() == null) {
            result.add("difficulty", "Difficulty is required");
        }
        if (content.tags().size() > MAX_TAGS) {
            result.add("tags", "At most " + MAX_TAGS + " tags");
        }
        for (int i = 0; i < content.tags().size(); i++) {
            if (!TAG.matcher(content.tags().get(i)).matches()) {
                result.add("tags[" + i + "]", "Tags are 1-40 letters, digits, spaces or _ . + # -");
            }
        }
        if (content.defaultMarks() == null || content.defaultMarks().signum() <= 0
                || content.defaultMarks().compareTo(MAX_DEFAULT_MARKS) > 0) {
            result.add("defaultMarks", "Default marks must be greater than 0 and at most " + MAX_DEFAULT_MARKS);
        }
        if (content.payload() == null) {
            return result.add("payload", "Payload is required").build();
        }
        var violations = switch (content.payload()) {
            case McqPayload p -> mcq.validate(p);
            case TrueFalsePayload p -> trueFalse.validate(p);
            case FibPayload p -> fib.validate(p);
        };
        return result.addAll("payload.", violations).build();
    }
}
