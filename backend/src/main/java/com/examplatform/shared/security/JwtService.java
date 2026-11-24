package com.examplatform.shared.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Issues and verifies ES256 access tokens (PRD AUTH-2, ARCHITECTURE §6.4). Claims: {@code sub} (userId),
 * {@code role}, {@code sid} (login session), {@code iat}, {@code iat_ms}, {@code exp}.
 */
@Component
public final class JwtService {

    public static final Duration ACCESS_TOKEN_TTL = Duration.ofMinutes(15);

    /**
     * Millisecond issue time. The registered {@code iat} claim has seconds precision, which would let a token minted
     * in the same second as a revocation survive it; revocation checks compare against this claim instead.
     */
    static final String ISSUED_AT_MILLIS = "iat_ms";

    private static final Pattern PEM_BLOCK =
            Pattern.compile("-----BEGIN ([A-Z ]+)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----");
    private static final JOSEObjectType JWT_TYPE = JOSEObjectType.JWT;

    /** Outcome of {@link #verify(String)}. */
    public sealed interface Verification permits Valid, Expired, Invalid {
    }

    public record Valid(CurrentUser user, Instant issuedAt) implements Verification {
    }

    public record Expired() implements Verification {
    }

    public record Invalid(String reason) implements Verification {
    }

    private final ECDSASigner signer;
    private final ECDSAVerifier verifier;
    private final Clock clock;

    public JwtService(JwtProperties props, Clock clock) {
        this.clock = clock;
        try {
            KeyFactory factory = KeyFactory.getInstance("EC");
            ECPrivateKey privateKey = (ECPrivateKey) factory.generatePrivate(
                    new PKCS8EncodedKeySpec(pemBlock(props.signingKeyPem(), "PRIVATE KEY")));
            ECPublicKey publicKey = (ECPublicKey) factory.generatePublic(
                    new X509EncodedKeySpec(pemBlock(props.signingKeyPem(), "PUBLIC KEY")));
            if (publicKey.getParams().getCurve().getField().getFieldSize() != 256) {
                throw new IllegalStateException("JWT signing key must be on curve P-256 (ES256)");
            }
            this.signer = new ECDSASigner(privateKey);
            this.verifier = new ECDSAVerifier(publicKey);
        } catch (GeneralSecurityException | JOSEException e) {
            throw new IllegalStateException("Invalid JWT signing key configuration", e);
        }
        String probe = issue(new UUID(0, 0), Role.STUDENT, "key-check");
        if (!(verify(probe) instanceof Valid)) {
            throw new IllegalStateException("JWT public key does not match the private key");
        }
    }

    public String issue(UUID userId, Role role, String sessionId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .claim("role", role.name())
                .claim("sid", sessionId)
                .claim(ISSUED_AT_MILLIS, now.toEpochMilli())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(issuedAt.plus(ACCESS_TOKEN_TTL)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).type(JWT_TYPE).build(), claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("JWT signing failed", e);
        }
        return jwt.serialize();
    }

    public Verification verify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())) {
                return new Invalid("unexpected algorithm");
            }
            if (!jwt.verify(verifier)) {
                return new Invalid("bad signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date exp = claims.getExpirationTime();
            Date iat = claims.getIssueTime();
            String sid = claims.getStringClaim("sid");
            String role = claims.getStringClaim("role");
            if (exp == null || iat == null || sid == null || role == null || claims.getSubject() == null) {
                return new Invalid("missing claims");
            }
            if (!clock.instant().isBefore(exp.toInstant())) {
                return new Expired();
            }
            CurrentUser user = new CurrentUser(
                    UUID.fromString(claims.getSubject()), Role.valueOf(role), sid, exp.toInstant());
            Long issuedAtMillis = claims.getLongClaim(ISSUED_AT_MILLIS);
            Instant issuedAt = issuedAtMillis != null ? Instant.ofEpochMilli(issuedAtMillis) : iat.toInstant();
            return new Valid(user, issuedAt);
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            return new Invalid("malformed token");
        }
    }

    private static byte[] pemBlock(String pem, String label) {
        Matcher matcher = PEM_BLOCK.matcher(pem);
        while (matcher.find()) {
            if (matcher.group(1).equals(label)) {
                return Base64.getMimeDecoder().decode(matcher.group(2));
            }
        }
        throw new IllegalStateException("JWT signing key PEM lacks a '" + label + "' block");
    }
}
