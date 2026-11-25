package com.examplatform.delivery.application;

import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.shared.coordination.SessionLock;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The single-session lock per attempt (PRD AUTH-6) plus heartbeat bookkeeping ({@code hb:attempts}, ARCHITECTURE
 * §5.3). Redis is primary; when it is unreachable the lock degrades to a compare-and-set on
 * {@code exam_attempts.active_session_id} with {@code session_seen_at} as heartbeat (PRD F8, ARCHITECTURE §7.3).
 */
@Component
class AttemptSessions {

    static final String HEARTBEATS = "hb:attempts";
    private static final Logger log = LoggerFactory.getLogger(AttemptSessions.class);

    enum Acquired {
        /** The lock was already ours. */
        REENTERED,
        /** The lock was free or expired and is now ours. */
        ACQUIRED,
        /** Another live session holds it. */
        HELD_ELSEWHERE
    }

    private final SessionLock lock;
    private final AttemptRuntimeDao dao;
    private final StringRedisTemplate redis;
    private final Clock clock;

    AttemptSessions(SessionLock lock, AttemptRuntimeDao dao, StringRedisTemplate redis, Clock clock) {
        this.lock = lock;
        this.dao = dao;
        this.redis = redis;
        this.clock = clock;
    }

    Acquired acquire(UUID attemptId, String sessionId) {
        try {
            return switch (lock.acquire(attemptId, sessionId, SessionLock.DEFAULT_TTL)) {
                case REENTERED -> Acquired.REENTERED;
                case ACQUIRED -> Acquired.ACQUIRED;
                case HELD_ELSEWHERE -> Acquired.HELD_ELSEWHERE;
            };
        } catch (RuntimeException e) {
            log.warn("Session lock store unavailable; using the PostgreSQL fallback for attempt {} ({})",
                    attemptId, e.getClass().getSimpleName());
            Instant now = clock.instant();
            AttemptRuntimeDao.SessionCas cas = dao.casSession(attemptId, sessionId, now,
                    now.minus(SessionLock.DEFAULT_TTL));
            if (!cas.acquired()) {
                return Acquired.HELD_ELSEWHERE;
            }
            return sessionId.equals(cas.previousHolder()) ? Acquired.REENTERED : Acquired.ACQUIRED;
        }
    }

    /**
     * Heartbeat renewal. If the TTL lapsed but nobody else took the lock, it is re-acquired.
     *
     * @return {@code false} if another session holds the lock
     */
    boolean renew(UUID attemptId, String sessionId) {
        try {
            return lock.renew(attemptId, sessionId, SessionLock.DEFAULT_TTL)
                    || lock.acquire(attemptId, sessionId, SessionLock.DEFAULT_TTL) != SessionLock.Outcome.HELD_ELSEWHERE;
        } catch (RuntimeException e) {
            return dao.touchSession(attemptId, sessionId, clock.instant());
        }
    }

    void release(UUID attemptId, String sessionId) {
        try {
            lock.release(attemptId, sessionId);
        } catch (RuntimeException e) {
            log.debug("Lock release skipped; it expires on its own ({})", e.getClass().getSimpleName());
        }
    }

    /** PRD AUTH-6: PROCTOR/ADMIN force-release; the caller audits. */
    boolean forceRelease(UUID attemptId) {
        return lock.forceRelease(attemptId);
    }

    /** PRD FLG-2 HEARTBEAT_LOST input: last heartbeat per running attempt. */
    void beat(UUID attemptId) {
        try {
            redis.opsForZSet().add(HEARTBEATS, attemptId.toString(), clock.millis());
        } catch (RuntimeException e) {
            log.debug("Heartbeat bookkeeping skipped ({})", e.getClass().getSimpleName());
        }
    }

    /** Ended attempts stop being tracked (ARCHITECTURE §5.3: member removed on terminal state). */
    void ended(UUID attemptId, String sessionId) {
        if (sessionId != null) {
            release(attemptId, sessionId);
        }
        try {
            redis.opsForZSet().remove(HEARTBEATS, attemptId.toString());
        } catch (RuntimeException e) {
            log.debug("Heartbeat removal skipped ({})", e.getClass().getSimpleName());
        }
    }
}
