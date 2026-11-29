package com.examplatform.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.identity.domain.PersonalDetails.Gender;
import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import testsupport.MutableClock;

class SelfServiceAccountTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00.250Z"));

    @Test
    @DisplayName("AUTH-8: a sign-up is an active candidate with an unverified address")
    void signUpIsCandidate() {
        User user = User.signUp(UUID.randomUUID(), " New@Example.com ", "New Person", "{bcrypt}h", clock.instant());
        assertThat(user.role()).isEqualTo(Role.STUDENT);
        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.emailVerified()).isFalse();
        assertThat(user.email()).isEqualTo("new@example.com");
        assertThat(user.canAttemptLogin(clock.instant())).isTrue();
    }

    @Test
    @DisplayName("AUTH-9: Google proving an unverified sign-up's address drops that password and ends its sessions")
    void googleTakesBackPreRegisteredAddress() {
        User squatted = User.signUp(UUID.randomUUID(), "owner@example.com", "Someone", "{bcrypt}attacker", clock.instant());
        Instant sessionIssued = clock.instant();
        clock.advance(Duration.ofSeconds(5));

        assertThat(squatted.linkGoogle("sub-1", clock.instant())).isTrue();

        assertThat(squatted.passwordHash()).isNull();
        assertThat(squatted.canAttemptLogin(clock.instant())).isFalse();
        assertThat(squatted.revokes(sessionIssued)).isTrue();
        assertThat(squatted.emailVerified()).isTrue();
        assertThat(squatted.googleSubject()).isEqualTo("sub-1");
        assertThat(squatted.linkGoogle("sub-1", clock.instant())).isFalse(); // same Google account again: no-op
    }

    @Test
    @DisplayName("AUTH-9: verified accounts keep their password; invited ones activate; other states and Google accounts are refused")
    void linkRules() {
        User invited = User.invite(UUID.randomUUID(), "inv@example.com", "Inv", null, Role.STUDENT, clock.instant());
        assertThat(invited.linkGoogle("sub-2", clock.instant())).isFalse();
        assertThat(invited.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(invited.canSignInWithGoogle()).isTrue();

        User admin = User.provisionActive(UUID.randomUUID(), "a@example.com", "A", Role.ADMIN, "{bcrypt}h", clock.instant());
        assertThat(admin.linkGoogle("sub-3", clock.instant())).isFalse();
        assertThat(admin.passwordHash()).isEqualTo("{bcrypt}h");
        assertThatThrownBy(() -> admin.linkGoogle("sub-other", clock.instant())).isInstanceOf(IdentityRuleViolation.class);

        User gone = User.provisionActive(UUID.randomUUID(), "g@example.com", "G", Role.STUDENT, "{bcrypt}h", clock.instant());
        gone.deactivate(clock.instant());
        assertThatThrownBy(() -> gone.linkGoogle("sub-4", clock.instant())).isInstanceOf(IdentityRuleViolation.class);

        User fromGoogle = User.fromGoogle(UUID.randomUUID(), "g2@example.com", "G2", "sub-5", clock.instant());
        assertThat(fromGoogle.role()).isEqualTo(Role.STUDENT);
        assertThat(fromGoogle.canAttemptLogin(clock.instant())).isFalse(); // no password
        assertThat(fromGoogle.canSignInWithGoogle()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "9876543210,+919876543210",
            "+91 98765 43210,+919876543210",
            "919876543210,+919876543210",
            "09876543210,+919876543210",
            "98765-43210,+919876543210"})
    @DisplayName("USR-6: contact numbers are normalized to +91 and ten digits")
    void normalizesContact(String typed, String stored) {
        assertThat(new PersonalDetails(null, null, typed, null).contactNumber()).isEqualTo(stored);
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345", "5876543210", "+14155550123", "98765432101", "abcdefghij"})
    @DisplayName("USR-6: anything but a 10-digit Indian mobile number starting with 6-9 is rejected")
    void rejectsBadContact(String typed) {
        assertThatThrownBy(() -> new PersonalDetails(null, null, typed, null)).isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("USR-6: self-described gender needs its text; other genders drop it; college length is bounded; all optional")
    void genderAndCollege() {
        assertThat(new PersonalDetails(Gender.SELF_DESCRIBED, "  Agender ", null, null).genderSelfDescribed()).isEqualTo("Agender");
        assertThat(new PersonalDetails(Gender.FEMALE, "ignored", null, null).genderSelfDescribed()).isNull();
        assertThatThrownBy(() -> new PersonalDetails(Gender.SELF_DESCRIBED, " ", null, null)).isInstanceOf(IdentityRuleViolation.class);
        assertThatThrownBy(() -> new PersonalDetails(null, null, null, "X")).isInstanceOf(IdentityRuleViolation.class);
        assertThatThrownBy(() -> new PersonalDetails(null, null, null, "C".repeat(151))).isInstanceOf(IdentityRuleViolation.class);
        assertThat(new PersonalDetails(null, null, " ", "  IIT   Madras ")).isEqualTo(new PersonalDetails(null, null, null, "IIT Madras"));
    }

    @Test
    @DisplayName("USR-6 / PRV-3: personal details are saved on the account and erased with it")
    void storedAndErased() {
        User user = User.signUp(UUID.randomUUID(), "p@example.com", "P", "{bcrypt}h", clock.instant());
        user.updatePersonalDetails(new PersonalDetails(Gender.MALE, null, "9876543210", "NIT Trichy"), clock.instant());
        assertThat(user.personalDetails().college()).isEqualTo("NIT Trichy");

        user.anonymize(clock.instant());

        assertThat(user.personalDetails()).isEqualTo(PersonalDetails.EMPTY);
        assertThat(user.googleSubject()).isNull();
    }
}
