package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.LiveIdentity;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * LiveKit access tokens and webhook signatures (ARCHITECTURE §1.3 "App ↔ LiveKit"): HS256 JWTs keyed by the API
 * secret, carrying LiveKit's {@code video} grant. Candidates may publish camera and screen only and subscribe to
 * nothing; staff join hidden and may only subscribe.
 */
@Component
class LiveKitTokens {

    private static final long CLOCK_SKEW_SECONDS = 30;

    private final LiveKitProperties props;
    private final Clock clock;

    LiveKitTokens(LiveKitProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    record Issued(String token, Instant expiresAt) {
    }

    /** PRD LIV-1: publish-only grant for the candidate's own attempt identity. */
    Issued candidate(String room, LiveIdentity.Candidate identity) {
        Map<String, Object> grant = new LinkedHashMap<>();
        grant.put("room", room);
        grant.put("roomJoin", true);
        grant.put("canPublish", true);
        grant.put("canSubscribe", false);
        grant.put("canPublishData", false);
        grant.put("canPublishSources", List.of("camera", "screen_share"));
        return sign(identity.value(), grant);
    }

    /** PRD LIV-2: hidden, subscribe-only grant for a proctor or admin. */
    Issued staff(String room, LiveIdentity.Staff identity) {
        Map<String, Object> grant = new LinkedHashMap<>();
        grant.put("room", room);
        grant.put("roomJoin", true);
        grant.put("canPublish", false);
        grant.put("canSubscribe", true);
        grant.put("canPublishData", false);
        grant.put("hidden", true);
        return sign(identity.value(), grant);
    }

    private Issued sign(String identity, Map<String, Object> grant) {
        Instant now = clock.instant();
        Instant expires = now.plus(props.tokenTtl());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(props.apiKey())
                .subject(identity)
                .notBeforeTime(Date.from(now.minusSeconds(5)))
                .expirationTime(Date.from(expires))
                .claim("video", grant)
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(new MACSigner(secret()));
        } catch (JOSEException e) {
            throw new IllegalStateException("LiveKit token signing failed", e);
        }
        return new Issued(jwt.serialize(), expires);
    }

    /**
     * LiveKit signs each webhook with a JWT in {@code Authorization} (issuer = API key) whose {@code sha256} claim is
     * the Base64 SHA-256 of the raw body.
     */
    boolean webhookValid(String authorization, byte[] body) {
        if (authorization == null || authorization.isBlank() || !props.configured()) {
            return false;
        }
        String token = authorization.startsWith("Bearer ") ? authorization.substring(7) : authorization;
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(secret()))) {
                return false;
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Instant now = clock.instant();
            Date exp = claims.getExpirationTime();
            Date nbf = claims.getNotBeforeTime();
            if (!props.apiKey().equals(claims.getIssuer())
                    || exp == null || exp.toInstant().isBefore(now.minusSeconds(CLOCK_SKEW_SECONDS))
                    || (nbf != null && nbf.toInstant().isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS)))) {
                return false;
            }
            String expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
            String claimed = claims.getStringClaim("sha256");
            return claimed != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    claimed.getBytes(StandardCharsets.US_ASCII));
        } catch (ParseException | JOSEException e) {
            return false;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] secret() {
        return props.apiSecret().getBytes(StandardCharsets.UTF_8);
    }
}
