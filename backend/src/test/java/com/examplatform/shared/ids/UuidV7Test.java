package com.examplatform.shared.ids;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import testsupport.MutableClock;

class UuidV7Test {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:15:30.123Z"));
    private final UuidV7 ids = new UuidV7(clock);

    @Test
    @DisplayName("ARCH §5.1: ids are RFC 9562 version 7 with the RFC variant")
    void versionAndVariant() {
        UUID id = ids.next();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    @DisplayName("ARCH §5.1: the embedded timestamp is the injected clock's millisecond")
    void embedsClockTime() {
        assertThat(UuidV7.timestampOf(ids.next())).isEqualTo(Instant.parse("2026-11-24T10:15:30.123Z"));
    }

    @Test
    @DisplayName("ARCH §5.1: ids from later milliseconds sort after earlier ones")
    void timeOrdered() {
        UUID earlier = ids.next();
        clock.advance(Duration.ofMillis(1));
        UUID later = ids.next();
        assertThat(later.toString()).isGreaterThan(earlier.toString());
    }

    @Test
    @DisplayName("ARCH §5.1: ids within one millisecond are still unique")
    void uniqueWithinMillisecond() {
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            assertThat(seen.add(ids.next())).isTrue();
        }
    }

    @Test
    @DisplayName("timestampOf rejects non-v7 ids")
    void rejectsOtherVersions() {
        assertThatThrownBy(() -> UuidV7.timestampOf(UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
    }
}
