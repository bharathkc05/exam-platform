package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.api.MatchMode;
import com.examplatform.assessment.domain.question.FibPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PRD QB-2/QB-3: 1–5 blanks, each with 1–20 accepted answers. REGEX answers must pass the
 * {@link RegexSafetyChecker} (compile, length ≤ 200, no catastrophic backtracking).
 */
public final class FibValidator implements QuestionValidator<FibPayload> {

    public static final int MIN_BLANKS = 1;
    public static final int MAX_BLANKS = 5;
    public static final int MAX_ACCEPTED = 20;
    /** Candidate answers are at most 500 characters (PRD SAV-7), so longer literals could never match. */
    public static final int MAX_ANSWER_LENGTH = 500;

    private final RegexSafetyChecker regexChecker;

    public FibValidator(RegexSafetyChecker regexChecker) {
        this.regexChecker = regexChecker;
    }

    @Override
    public List<ValidationResult.Violation> validate(FibPayload payload) {
        List<ValidationResult.Violation> violations = new ArrayList<>();
        List<FibPayload.FibBlank> blanks = payload.blanks();
        if (blanks.size() < MIN_BLANKS || blanks.size() > MAX_BLANKS) {
            violations.add(new ValidationResult.Violation("blanks",
                    "A fill-in-the-blank question needs " + MIN_BLANKS + " to " + MAX_BLANKS + " blanks"));
        }
        for (int b = 0; b < blanks.size(); b++) {
            FibPayload.FibBlank blank = blanks.get(b);
            String path = "blanks[" + b + "]";
            if (blank.accepted().isEmpty() || blank.accepted().size() > MAX_ACCEPTED) {
                violations.add(new ValidationResult.Violation(path + ".accepted",
                        "Each blank needs 1 to " + MAX_ACCEPTED + " accepted answers"));
            }
            for (int a = 0; a < blank.accepted().size(); a++) {
                String answer = blank.accepted().get(a);
                String answerPath = path + ".accepted[" + a + "]";
                if (answer == null || answer.isBlank()) {
                    violations.add(new ValidationResult.Violation(answerPath, "Accepted answers must not be blank"));
                    continue;
                }
                if (blank.mode() == MatchMode.REGEX) {
                    Optional<String> problem = regexChecker.check(answer);
                    problem.ifPresent(message -> violations.add(new ValidationResult.Violation(answerPath, message)));
                } else if (answer.length() > MAX_ANSWER_LENGTH) {
                    violations.add(new ValidationResult.Violation(answerPath,
                            "Accepted answers are at most " + MAX_ANSWER_LENGTH + " characters"));
                }
            }
        }
        return violations;
    }
}
