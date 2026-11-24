package com.examplatform.assessment.domain.validation;

import com.examplatform.assessment.domain.grading.TimeBoundedRegex;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Authoring-time ReDoS guard for FILL_BLANK regex answers (PRD QB-3, F19). A pattern is rejected if it
 * <ol>
 *   <li>is longer than 200 characters or does not compile;</li>
 *   <li>uses back-references (super-linear by nature);</li>
 *   <li>quantifies a group that itself contains a quantifier, e.g. {@code (a+)+} (static nested-quantifier check);</li>
 *   <li>exceeds the grading budget on any adversarial probe: repetitions of characters taken from the pattern,
 *       up to 500 characters (the maximum answer length, PRD SAV-7), each followed by a mismatching tail.</li>
 * </ol>
 * Matching is always full-match, so patterns are implicitly anchored. Grading still enforces the 50 ms cap, so
 * anything the heuristics miss degrades to "not matched", never to a hung worker.
 */
public final class RegexSafetyChecker {

    public static final int MAX_PATTERN_LENGTH = 200;
    private static final int[] PROBE_LENGTHS = {16, 64, 256, 500};
    private static final String TAILS = "!\u0000";
    private static final Pattern BACK_REFERENCE = Pattern.compile("(?<!\\\\)(?:\\\\\\\\)*\\\\(?:[1-9]|k<)");
    private static final Pattern NESTED_QUANTIFIER = Pattern.compile(
            "\\((?:[^()\\\\]|\\\\.)*(?:[*+]|\\{\\d+,\\d*})(?:[^()\\\\]|\\\\.)*\\)(?:[*+]|\\{\\d+,\\d*})");

    private final Duration probeBudget;

    public RegexSafetyChecker() {
        this(TimeBoundedRegex.GRADING_BUDGET);
    }

    RegexSafetyChecker(Duration probeBudget) {
        this.probeBudget = probeBudget;
    }

    /** @return the reason the pattern is unsafe or invalid, or empty if it may be used */
    public Optional<String> check(String regex) {
        if (regex == null || regex.isEmpty()) {
            return Optional.of("Regex must not be empty");
        }
        if (regex.length() > MAX_PATTERN_LENGTH) {
            return Optional.of("Regex is longer than " + MAX_PATTERN_LENGTH + " characters");
        }
        Pattern pattern;
        try {
            pattern = Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            return Optional.of("Regex does not compile: " + e.getDescription());
        }
        if (BACK_REFERENCE.matcher(regex).find()) {
            return Optional.of("Regex back-references are not allowed");
        }
        if (NESTED_QUANTIFIER.matcher(regex).find()) {
            return Optional.of("Regex nests quantifiers (e.g. (a+)+), which can cause catastrophic backtracking");
        }
        for (String probe : probes(regex)) {
            if (TimeBoundedRegex.fullMatch(pattern, probe, probeBudget) == TimeBoundedRegex.Outcome.TIMEOUT) {
                return Optional.of("Regex is too slow on adversarial input (possible catastrophic backtracking)");
            }
        }
        return Optional.empty();
    }

    /** Adversarial inputs built from the characters the pattern mentions, plus a few generic ones. */
    static List<String> probes(String regex) {
        Set<Character> alphabet = new LinkedHashSet<>();
        for (char c : regex.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == ' ' || c == '-' || c == '.' || c == '_') {
                alphabet.add(c);
            }
            if (alphabet.size() >= 12) {
                break;
            }
        }
        alphabet.add('a');
        alphabet.add('1');
        alphabet.add(' ');
        List<String> probes = new ArrayList<>();
        for (char c : alphabet) {
            for (int length : PROBE_LENGTHS) {
                String run = String.valueOf(c).repeat(length);
                probes.add(run);
                for (char tail : TAILS.toCharArray()) {
                    probes.add(run.substring(1) + tail);
                }
            }
        }
        return probes;
    }
}
