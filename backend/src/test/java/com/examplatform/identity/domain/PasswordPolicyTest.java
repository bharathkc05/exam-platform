package com.examplatform.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"short", "elevenchars", "aaaaaaaaaaaaaaaa"})
    @DisplayName("NFR-6: passwords under 12 characters or of one repeated character are rejected")
    void rejectsWeak(String password) {
        assertThat(PasswordPolicy.violation(password, "user@example.com")).isPresent();
    }

    @Test
    @DisplayName("NFR-6: passwords containing the email local part are rejected")
    void rejectsEmailDerived() {
        assertThat(PasswordPolicy.violation("my-alice.smith-2026", "alice.smith@example.com")).isPresent();
        assertThat(PasswordPolicy.violation("alice@example.com", "alice@example.com")).isPresent();
    }

    @Test
    @DisplayName("NFR-6: long passphrases without composition rules are accepted; over 128 characters rejected")
    void lengthBounds() {
        assertThat(PasswordPolicy.violation("correct horse battery staple", "bob@example.com")).isEmpty();
        assertThat(PasswordPolicy.violation("x".repeat(64) + "y".repeat(65), "bob@example.com")).isPresent();
    }
}
