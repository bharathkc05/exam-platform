package com.examplatform.audit.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

/**
 * The audit hash chain (PRD AUD-2): {@code hash = SHA-256(prevHash ‖ canonical(entry))}. Any change to a stored row, or
 * a deleted or reordered row, breaks the chain from that point on. Pure: no framework.
 */
public final class HashChain {

    /** The chain starts from 32 zero bytes. */
    private static final byte[] GENESIS = new byte[32];

    private HashChain() {
    }

    /**
     * One audit entry as hashed. {@code canonicalDetails} is the details JSON with sorted keys and normalized numbers
     * ({@link CanonicalJson}), so it hashes the same before storage and after reading it back.
     */
    public record Entry(long seq, UUID eventId, Instant occurredAt, UUID actorId, String actorRole, String action,
                        String targetType, UUID targetId, UUID examId, UUID attemptId, String ip, String reason,
                        String canonicalDetails) {

        String canonical() {
            return String.join("\n", Long.toString(seq), str(eventId), Long.toString(occurredAt.toEpochMilli()),
                    str(actorId), str(actorRole), action, targetType, str(targetId), str(examId), str(attemptId), str(ip),
                    str(reason), canonicalDetails);
        }

        private static String str(Object value) {
            return value == null ? "" : value.toString();
        }
    }

    public static byte[] next(byte[] prevHash, Entry entry) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(prevHash);
            digest.update(entry.canonical().getBytes(StandardCharsets.UTF_8));
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static boolean matches(byte[] expected, byte[] actual) {
        return MessageDigest.isEqual(expected, actual);
    }

    public static byte[] genesis() {
        return Arrays.copyOf(GENESIS, GENESIS.length);
    }
}
