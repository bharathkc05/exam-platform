package com.examplatform.proctoring.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.proctoring.domain.LiveIdentity;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LiveKitTokensTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");
    private static final String KEY = "key";
    private static final String SECRET = "secret-0123456789abcdef0123456789abcdef";
    private final LiveKitTokens tokens = new LiveKitTokens(
            new LiveKitProperties("wss://live.test", KEY, SECRET, Duration.ofMinutes(10)), Clock.fixed(NOW, ZoneOffset.UTC));

    private static String webhookJwt(byte[] body, String secret, String issuer, Instant exp) throws Exception {
        String hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer(issuer).expirationTime(Date.from(exp)).claim("sha256", hash).build());
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    @Test
    @DisplayName("LIV-1: the candidate grant publishes camera and screen only, subscribes to nothing, and expires with the TTL")
    @SuppressWarnings("unchecked")
    void candidateGrant() throws Exception {
        UUID attempt = UUID.randomUUID();
        LiveKitTokens.Issued issued = tokens.candidate("exam-1", new LiveIdentity.Candidate(attempt));
        JWTClaimsSet claims = SignedJWT.parse(issued.token()).getJWTClaimsSet();
        Map<String, Object> video = (Map<String, Object>) claims.getClaim("video");
        assertThat(claims.getIssuer()).isEqualTo(KEY);
        assertThat(claims.getSubject()).isEqualTo("c:" + attempt);
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));
        assertThat(video).containsEntry("room", "exam-1").containsEntry("canPublish", true)
                .containsEntry("canSubscribe", false).containsEntry("canPublishData", false);
        assertThat((Iterable<Object>) video.get("canPublishSources")).containsExactly("camera", "screen_share");
        assertThat(video).doesNotContainKey("hidden");
    }

    @Test
    @DisplayName("LIV-2: the staff grant is hidden and subscribe-only")
    @SuppressWarnings("unchecked")
    void staffGrant() throws Exception {
        LiveKitTokens.Issued issued = tokens.staff("exam-1", new LiveIdentity.Staff(UUID.randomUUID()));
        Map<String, Object> video = (Map<String, Object>) SignedJWT.parse(issued.token()).getJWTClaimsSet().getClaim("video");
        assertThat(video).containsEntry("hidden", true).containsEntry("canPublish", false).containsEntry("canSubscribe", true);
    }

    @Test
    @DisplayName("LIV-2: webhooks verify only with our secret, our key as issuer, an unexpired token and the exact body hash")
    void webhookSignature() throws Exception {
        byte[] body = "{\"event\":\"participant_joined\"}".getBytes(StandardCharsets.UTF_8);
        Instant later = NOW.plusSeconds(300);
        assertThat(tokens.webhookValid(webhookJwt(body, SECRET, KEY, later), body)).isTrue();
        assertThat(tokens.webhookValid("Bearer " + webhookJwt(body, SECRET, KEY, later), body)).isTrue();
        assertThat(tokens.webhookValid(webhookJwt(body, "other-0123456789abcdef0123456789abcdef", KEY, later), body)).isFalse();
        assertThat(tokens.webhookValid(webhookJwt(body, SECRET, "someone-else", later), body)).isFalse();
        assertThat(tokens.webhookValid(webhookJwt(body, SECRET, KEY, NOW.minusSeconds(120)), body)).isFalse();
        assertThat(tokens.webhookValid(webhookJwt(body, SECRET, KEY, later), "{}".getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(tokens.webhookValid(null, body)).isFalse();
        assertThat(tokens.webhookValid("not-a-jwt", body)).isFalse();
    }

    @Test
    @DisplayName("LIV-1: without a key and a long enough secret, live proctoring counts as unconfigured")
    void configured() {
        assertThat(new LiveKitProperties("u", "", SECRET, Duration.ofMinutes(1)).configured()).isFalse();
        assertThat(new LiveKitProperties("u", KEY, "short", Duration.ofMinutes(1)).configured()).isFalse();
        assertThat(new LiveKitProperties("u", KEY, SECRET, Duration.ofMinutes(1)).configured()).isTrue();
    }
}
