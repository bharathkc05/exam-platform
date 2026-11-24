package com.examplatform.shared.coordination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.IntegrationTestSupport;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SessionLockIT extends IntegrationTestSupport {

    @Autowired SessionLock lock;
    @Autowired UuidV7 ids;

    @Test
    @DisplayName("AUTH-6: a second session is blocked while the first holds the lock")
    void secondSessionBlocked() {
        UUID attempt = ids.next();
        assertThat(lock.acquire(attempt, "browser-A", SessionLock.DEFAULT_TTL)).isEqualTo(SessionLock.Outcome.ACQUIRED);
        assertThat(lock.acquire(attempt, "browser-B", SessionLock.DEFAULT_TTL))
                .isEqualTo(SessionLock.Outcome.HELD_ELSEWHERE);
        assertThat(lock.acquire(attempt, "browser-A", SessionLock.DEFAULT_TTL)).isEqualTo(SessionLock.Outcome.REENTERED);
    }

    @Test
    @DisplayName("AUTH-6: only the holder can renew or release the lock")
    void onlyHolderRenewsOrReleases() {
        UUID attempt = ids.next();
        lock.acquire(attempt, "browser-A", SessionLock.DEFAULT_TTL);
        assertThat(lock.renew(attempt, "browser-B", SessionLock.DEFAULT_TTL)).isFalse();
        assertThat(lock.release(attempt, "browser-B")).isFalse();
        assertThat(lock.renew(attempt, "browser-A", SessionLock.DEFAULT_TTL)).isTrue();
        assertThat(lock.release(attempt, "browser-A")).isTrue();
        assertThat(lock.acquire(attempt, "browser-B", SessionLock.DEFAULT_TTL)).isEqualTo(SessionLock.Outcome.ACQUIRED);
    }

    @Test
    @DisplayName("AUTH-6: once the holder stops heartbeating, the lock expires and another session takes over")
    void expiredLockCanBeTakenOver() {
        UUID attempt = ids.next();
        lock.acquire(attempt, "browser-A", Duration.ofMillis(300));
        await().atMost(Duration.ofSeconds(5)).until(() ->
                lock.acquire(attempt, "browser-B", SessionLock.DEFAULT_TTL) == SessionLock.Outcome.ACQUIRED);
        assertThat(lock.renew(attempt, "browser-A", SessionLock.DEFAULT_TTL)).as("stale holder").isFalse();
    }

    @Test
    @DisplayName("AUTH-6: PROCTOR/ADMIN force-release frees the lock")
    void forceRelease() {
        UUID attempt = ids.next();
        lock.acquire(attempt, "browser-A", SessionLock.DEFAULT_TTL);
        assertThat(lock.forceRelease(attempt)).isTrue();
        assertThat(lock.acquire(attempt, "browser-B", SessionLock.DEFAULT_TTL)).isEqualTo(SessionLock.Outcome.ACQUIRED);
    }
}
