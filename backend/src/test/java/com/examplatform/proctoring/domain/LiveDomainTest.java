package com.examplatform.proctoring.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.proctoring.domain.LivePresence.Change;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LiveDomainTest {

    private static final Instant T = Instant.parse("2026-11-27T10:00:00Z");

    @Test
    @DisplayName("LIV-1: identities round-trip and nothing we did not issue is accepted")
    void identities() {
        UUID id = UUID.randomUUID();
        assertThat(LiveIdentity.parse(new LiveIdentity.Candidate(id).value())).contains(new LiveIdentity.Candidate(id));
        assertThat(LiveIdentity.parse(new LiveIdentity.Staff(id).value())).contains(new LiveIdentity.Staff(id));
        assertThat(LiveIdentity.parse("x:" + id)).isEmpty();
        assertThat(LiveIdentity.parse("c:not-a-uuid")).isEmpty();
        assertThat(LiveIdentity.parse(null)).isEmpty();
        assertThat(LiveIdentity.examOf(LiveIdentity.room(id))).contains(id);
        assertThat(LiveIdentity.examOf("other-room")).isEmpty();
    }

    @Test
    @DisplayName("LIV-2: tiles follow joins, published tracks and leaves")
    void presence() {
        LivePresence p = LivePresence.NONE.apply(Change.JOINED, T).apply(Change.CAMERA_ON, T.plusSeconds(1))
                .apply(Change.SCREEN_ON, T.plusSeconds(2));
        assertThat(p).isEqualTo(new LivePresence(true, true, true, T.plusSeconds(2)));
        assertThat(p.apply(Change.SCREEN_OFF, T.plusSeconds(3))).isEqualTo(new LivePresence(true, true, false, T.plusSeconds(3)));
        assertThat(p.apply(Change.LEFT, T.plusSeconds(4))).isEqualTo(new LivePresence(false, false, false, T.plusSeconds(4)));
    }

    @Test
    @DisplayName("LIV-6: a late, older webhook does not undo a newer state")
    void outOfOrder() {
        LivePresence left = LivePresence.NONE.apply(Change.JOINED, T).apply(Change.LEFT, T.plusSeconds(10));
        assertThat(left.apply(Change.CAMERA_ON, T.plusSeconds(5))).isEqualTo(left);
    }
}
