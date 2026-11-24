package com.examplatform.shared.ids;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Generates RFC 9562 version-7 UUIDs: 48-bit Unix epoch milliseconds followed by random bits. Time-ordered
 * IDs keep B-tree inserts append-mostly (ARCHITECTURE §5.1).
 */
@Component
public final class UuidV7 {

    private static final long VERSION_7 = 0x7L << 12;
    private static final long VARIANT_RFC = 0x8000_0000_0000_0000L;
    private static final long RAND_B_MASK = 0x3FFF_FFFF_FFFF_FFFFL;

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public UuidV7(Clock clock) {
        this.clock = clock;
    }

    public UUID next() {
        long millis = clock.millis();
        long randA = random.nextInt(1 << 12);
        long msb = (millis << 16) | VERSION_7 | randA;
        long lsb = VARIANT_RFC | (random.nextLong() & RAND_B_MASK);
        return new UUID(msb, lsb);
    }

    /** Extracts the embedded creation time of a version-7 UUID. */
    public static Instant timestampOf(UUID id) {
        if (id.version() != 7) {
            throw new IllegalArgumentException("not a version-7 UUID: " + id);
        }
        return Instant.ofEpochMilli(id.getMostSignificantBits() >>> 16);
    }
}
