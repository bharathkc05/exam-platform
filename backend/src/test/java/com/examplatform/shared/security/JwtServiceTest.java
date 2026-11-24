package com.examplatform.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import testsupport.MutableClock;
import testsupport.TestJwtKeys;

class JwtServiceTest {

    private static final String PEM = TestJwtKeys.newPem();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final JwtService jwt = new JwtService(new JwtProperties(PEM), clock);
    private final UUID userId = UUID.fromString("0192f0a0-0000-7000-8000-000000000001");

    @Test
    @DisplayName("AUTH-2: an issued token verifies to the same user, role and session")
    void roundTrip() {
        String token = jwt.issue(userId, Role.PROCTOR, "sid-1");

        var result = jwt.verify(token);

        assertThat(result).isInstanceOf(JwtService.Valid.class);
        CurrentUser user = ((JwtService.Valid) result).user();
        assertThat(user.userId()).isEqualTo(userId);
        assertThat(user.role()).isEqualTo(Role.PROCTOR);
        assertThat(user.sessionId()).isEqualTo("sid-1");
        assertThat(user.tokenExpiresAt()).isEqualTo(Instant.parse("2026-11-24T10:15:00Z"));
        assertThat(user.getName()).isEqualTo(userId.toString());
    }

    @Test
    @DisplayName("ARCH §6.4.2: the verified issue time has millisecond precision (iat_ms), not the seconds of iat")
    void millisecondIssueTime() {
        clock.advance(java.time.Duration.ofMillis(345));
        String token = jwt.issue(userId, Role.STUDENT, "sid");
        assertThat(((JwtService.Valid) jwt.verify(token)).issuedAt()).isEqualTo(Instant.parse("2026-11-24T10:00:00.345Z"));
    }

    @Test
    @DisplayName("AUTH-2: access tokens expire after exactly 15 minutes")
    void expiresAfterFifteenMinutes() {
        String token = jwt.issue(userId, Role.STUDENT, "sid");
        clock.advance(Duration.ofMinutes(15).minusSeconds(1));
        assertThat(jwt.verify(token)).isInstanceOf(JwtService.Valid.class);
        clock.advance(Duration.ofSeconds(1));
        assertThat(jwt.verify(token)).isInstanceOf(JwtService.Expired.class);
    }

    @Test
    @DisplayName("AUTH-2: a token signed with another key is invalid")
    void rejectsForeignSignature() {
        JwtService other = new JwtService(new JwtProperties(TestJwtKeys.newPem()), clock);
        assertThat(jwt.verify(other.issue(userId, Role.ADMIN, "sid"))).isInstanceOf(JwtService.Invalid.class);
    }

    @Test
    @DisplayName("AUTH-2: tampered payloads and garbage are invalid")
    void rejectsTampering() {
        String token = jwt.issue(userId, Role.STUDENT, "sid");
        String[] parts = token.split("\\.");
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\",\"role\":\"ADMIN\",\"sid\":\"sid\",\"iat\":1,\"exp\":9999999999}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(jwt.verify(parts[0] + "." + forgedPayload + "." + parts[2])).isInstanceOf(JwtService.Invalid.class);
        assertThat(jwt.verify("not-a-jwt")).isInstanceOf(JwtService.Invalid.class);
    }

    @Test
    @DisplayName("ARCH §6.4: only P-256 (ES256) keys are accepted")
    void rejectsOtherCurves() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties(TestJwtKeys.newPem("secp384r1")), clock))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("ARCH §6.4: a public key that does not match the private key fails fast at startup")
    void rejectsMismatchedKeyPair() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties(TestJwtKeys.mismatchedPem()), clock))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not match");
    }
}
