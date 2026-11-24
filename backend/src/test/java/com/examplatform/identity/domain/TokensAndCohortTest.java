package com.examplatform.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import testsupport.MutableClock;

class TokensAndCohortTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));

    @Test
    @DisplayName("USR-2: invite tokens are valid for 72 hours and single-use")
    void inviteTokenSingleUse() {
        ActionToken token = new ActionToken(UUID.randomUUID(), UUID.randomUUID(), ActionToken.Purpose.INVITE,
                new byte[32], clock.instant());
        assertThat(token.expiresAt()).isEqualTo(clock.instant().plus(Duration.ofHours(72)));
        token.consume(ActionToken.Purpose.INVITE, clock.instant());
        assertThatThrownBy(() -> token.consume(ActionToken.Purpose.INVITE, clock.instant()))
                .isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("AUTH-1: reset tokens expire after 15 minutes and cannot serve another purpose")
    void resetTokenExpiryAndPurpose() {
        ActionToken token = new ActionToken(UUID.randomUUID(), UUID.randomUUID(), ActionToken.Purpose.PASSWORD_RESET,
                new byte[32], clock.instant());
        assertThatThrownBy(() -> token.consume(ActionToken.Purpose.INVITE, clock.instant()))
                .isInstanceOf(IdentityRuleViolation.class);
        clock.advance(Duration.ofMinutes(15));
        assertThatThrownBy(() -> token.consume(ActionToken.Purpose.PASSWORD_RESET, clock.instant()))
                .isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("AUTH-2: refresh tokens live 8 hours")
    void refreshTokenTtl() {
        RefreshToken token = new RefreshToken(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new byte[32],
                clock.instant(), "10.0.0.1", "ua");
        assertThat(token.isUsable(clock.instant().plus(Duration.ofHours(8)).minusSeconds(1))).isTrue();
        assertThat(token.isUsable(clock.instant().plus(Duration.ofHours(8)))).isFalse();
        assertThat(token.wasRevoked()).isFalse();
    }

    @Test
    @DisplayName("USR-3: cohort codes are normalized to upper case and validated")
    void cohortCodes() {
        assertThat(Cohort.normalizeCode(" cse-2026_a ")).isEqualTo("CSE-2026_A");
        assertThatThrownBy(() -> Cohort.normalizeCode("x")).isInstanceOf(IdentityRuleViolation.class);
        assertThatThrownBy(() -> Cohort.normalizeCode("has space")).isInstanceOf(IdentityRuleViolation.class);
    }

    @Test
    @DisplayName("USR-3: replacing members reports exactly who was added and removed")
    void replaceMembersDiff() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        Cohort cohort = new Cohort(UUID.randomUUID(), "CSE", "CSE batch", UUID.randomUUID(), clock.instant());
        cohort.replaceMembers(Set.of(a, b));

        Cohort.MembershipChange change = cohort.replaceMembers(Set.of(b, c));

        assertThat(change.added()).containsExactly(c);
        assertThat(change.removed()).containsExactly(a);
        assertThat(cohort.memberIds()).containsExactlyInAnyOrder(b, c);
    }
}
