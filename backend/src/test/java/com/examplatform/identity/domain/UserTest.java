package com.examplatform.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import testsupport.MutableClock;

class UserTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00.250Z"));

    private User activeUser() {
        return User.provisionActive(UUID.randomUUID(), " Alice@Example.COM ", "Alice", Role.STUDENT, "{bcrypt}hash",
                clock.instant());
    }

    @Test
    @DisplayName("USR-1: emails are normalized (trimmed, lowercased) for uniqueness")
    void normalizesEmail() {
        assertThat(activeUser().email()).isEqualTo("alice@example.com");
    }

    @Test
    @DisplayName("USR-2: invited users have no password and cannot log in until they accept the invite")
    void invitedUserCannotLogIn() {
        User user = User.invite(UUID.randomUUID(), "bob@example.com", "Bob", "EXT-1", Role.STUDENT, clock.instant());
        assertThat(user.status()).isEqualTo(UserStatus.INVITED);
        assertThat(user.canAttemptLogin(clock.instant())).isFalse();

        user.acceptInvite("{bcrypt}x", clock.instant());

        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.canAttemptLogin(clock.instant())).isTrue();
        assertThatThrownBy(() -> user.acceptInvite("{bcrypt}y", clock.instant()))
                .isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("AUTH-5: 5 consecutive failures lock the account for 15 minutes")
    void lockoutAfterFiveFailures() {
        User user = activeUser();
        for (int i = 1; i < User.MAX_FAILED_LOGINS; i++) {
            assertThat(user.recordFailedLogin(clock.instant())).isFalse();
        }
        assertThat(user.recordFailedLogin(clock.instant())).isTrue();
        assertThat(user.canAttemptLogin(clock.instant())).isFalse();

        clock.advance(User.LOCKOUT.minusSeconds(1));
        assertThat(user.isLocked(clock.instant())).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(user.canAttemptLogin(clock.instant())).isTrue();
    }

    @Test
    @DisplayName("AUTH-5: a successful login resets the failure counter")
    void successResetsFailures() {
        User user = activeUser();
        for (int i = 1; i < User.MAX_FAILED_LOGINS; i++) {
            user.recordFailedLogin(clock.instant());
        }
        user.recordSuccessfulLogin(clock.instant());
        assertThat(user.recordFailedLogin(clock.instant())).as("counter restarted").isFalse();
    }

    @Test
    @DisplayName("ARCH §6.4.2: a role change revokes tokens issued earlier but not tokens issued afterwards")
    void roleChangeRevokesEarlierTokens() {
        User user = activeUser();
        Instant issuedBefore = clock.instant();
        clock.advance(Duration.ofSeconds(5));

        assertThat(user.changeRole(Role.EXAMINER, clock.instant())).isTrue();

        assertThat(user.revokes(issuedBefore)).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(user.revokes(clock.instant())).isFalse();
        assertThat(user.changeRole(Role.EXAMINER, clock.instant())).as("no-op").isFalse();
    }

    @Test
    @DisplayName("AUTH-7: revocation is millisecond-exact, so a token minted earlier in the same second is revoked")
    void sameSecondRevocation() {
        User user = activeUser();
        clock.advance(Duration.ofMillis(100));
        Instant issued = clock.instant();
        clock.advance(Duration.ofMillis(200));

        user.deactivate(clock.instant());

        assertThat(issued.getEpochSecond()).isEqualTo(clock.instant().getEpochSecond());
        assertThat(user.revokes(issued)).isTrue();
        assertThat(user.revokes(clock.instant().plusMillis(1))).isFalse();
    }

    @Test
    @DisplayName("AUTH-7: deactivation blocks login and revokes sessions; reactivation restores the prior state")
    void deactivateAndReactivate() {
        User user = activeUser();
        Instant issuedBefore = clock.instant();
        clock.advance(Duration.ofSeconds(2));

        user.deactivate(clock.instant());

        assertThat(user.status()).isEqualTo(UserStatus.DEACTIVATED);
        assertThat(user.canAttemptLogin(clock.instant())).isFalse();
        assertThat(user.revokes(issuedBefore)).isTrue();

        user.reactivate(clock.instant());
        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThatThrownBy(() -> user.reactivate(clock.instant())).isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("USR-2: a deactivated invitee returns to INVITED, not ACTIVE")
    void reactivatedInviteeStaysInvited() {
        User user = User.invite(UUID.randomUUID(), "c@example.com", "C", null, Role.STUDENT, clock.instant());
        user.deactivate(clock.instant());
        user.reactivate(clock.instant());
        assertThat(user.status()).isEqualTo(UserStatus.INVITED);
    }

    @Test
    @DisplayName("AUTH-1: a password reset revokes every earlier session")
    void passwordResetRevokesSessions() {
        User user = activeUser();
        Instant issuedBefore = clock.instant();
        clock.advance(Duration.ofSeconds(1));
        user.resetPassword("{bcrypt}new", clock.instant());
        assertThat(user.revokes(issuedBefore)).isTrue();
    }

    @Test
    @DisplayName("USR-4: default extra time is bounded to 0..100 %")
    void accommodationBounds() {
        User user = activeUser();
        user.setAccommodationDefaults(25, true, clock.instant());
        assertThat(user.defaultExtraTimePct()).isEqualTo(25);
        assertThat(user.defaultAccessibilityMode()).isTrue();
        assertThatThrownBy(() -> user.setAccommodationDefaults(101, false, clock.instant()))
                .isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("PRV-3 / USR-5: anonymization replaces every personal field, ends sessions and cannot be repeated or undone")
    void anonymize() {
        User user = activeUser();
        Instant issued = clock.instant();
        clock.advance(Duration.ofSeconds(1));
        user.anonymize(clock.instant());

        assertThat(user.status()).isEqualTo(UserStatus.ANONYMIZED);
        assertThat(user.email()).isEqualTo("erased-" + user.id() + "@anonymized.invalid");
        assertThat(user.fullName()).isEqualTo("Erased user");
        assertThat(user.externalId()).isNull();
        assertThat(user.passwordHash()).isNull();
        assertThat(user.revokes(issued)).isTrue();
        assertThat(user.canAttemptLogin(clock.instant())).isFalse();
        assertThatThrownBy(() -> user.anonymize(clock.instant())).isInstanceOf(IdentityRuleViolation.class);
        assertThatThrownBy(() -> user.updateProfile("Alice", null, clock.instant())).isInstanceOf(IdentityRuleViolation.class);
    }
}
