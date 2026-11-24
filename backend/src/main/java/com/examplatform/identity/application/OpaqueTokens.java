package com.examplatform.identity.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

/**
 * High-entropy opaque tokens (refresh, invite, password reset). Only the SHA-256 hash is persisted, so a
 * database leak does not yield usable tokens. Raw values are never logged (invariant 11).
 */
@Component
class OpaqueTokens {

    record Issued(String raw, byte[] hash) {
    }

    private static final int BYTES = 32;
    private final SecureRandom random = new SecureRandom();

    Issued issue() {
        byte[] bytes = new byte[BYTES];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new Issued(raw, hash(raw));
    }

    static byte[] hash(String raw) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
