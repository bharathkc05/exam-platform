package com.examplatform.identity.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * Password rules (OWASP ASVS L2 §2.1, PRD NFR-6): length 12–128, no composition rules, not derived from the
 * account email. Pure; unit-tested directly.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    private PasswordPolicy() {
    }

    /** @return the violated rule, or empty if the password is acceptable */
    public static Optional<String> violation(String password, String email) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
            return Optional.of("Password must be at least " + MIN_LENGTH + " characters");
        }
        if (password.codePointCount(0, password.length()) > MAX_LENGTH) {
            return Optional.of("Password must be at most " + MAX_LENGTH + " characters");
        }
        if (password.isBlank() || password.chars().distinct().count() == 1) {
            return Optional.of("Password must not repeat a single character");
        }
        if (email != null) {
            String lowered = password.toLowerCase(Locale.ROOT);
            String normalizedEmail = email.toLowerCase(Locale.ROOT);
            String localPart = normalizedEmail.contains("@")
                    ? normalizedEmail.substring(0, normalizedEmail.indexOf('@'))
                    : normalizedEmail;
            if (lowered.equals(normalizedEmail) || (localPart.length() >= 4 && lowered.contains(localPart))) {
                return Optional.of("Password must not contain your email address");
            }
        }
        return Optional.empty();
    }
}
