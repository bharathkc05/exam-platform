package com.examplatform.shared.coordination;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Single-session lock per attempt (PRD AUTH-6, ARCHITECTURE §5.3 {@code attempt:lock:{attemptId}}). All
 * operations are atomic Lua compare-and-act scripts, so a stale session can never renew or release a lock
 * that another session has taken over.
 */
@Component
public class SessionLock {

    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    /** 1 = already held by the caller (TTL refreshed), 2 = newly acquired, 0 = held by another session. */
    private static final RedisScript<Long> ACQUIRE = RedisScript.of("""
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] then
              redis.call('PEXPIRE', KEYS[1], ARGV[2])
              return 1
            end
            if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
              return 2
            end
            return 0
            """, Long.class);

    private static final RedisScript<Long> RENEW = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            return 0
            """, Long.class);

    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    public enum Outcome {
        /** The caller already held the lock; its TTL was refreshed. */
        REENTERED,
        /** The lock was free (never held, released, or expired) and now belongs to the caller. */
        ACQUIRED,
        /** Another live session holds the lock. */
        HELD_ELSEWHERE
    }

    private final StringRedisTemplate redis;

    public SessionLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Outcome acquire(UUID attemptId, String sessionId, Duration ttl) {
        Long result = redis.execute(ACQUIRE, List.of(key(attemptId)), sessionId, Long.toString(ttl.toMillis()));
        return switch (result == null ? 0 : result.intValue()) {
            case 1 -> Outcome.REENTERED;
            case 2 -> Outcome.ACQUIRED;
            default -> Outcome.HELD_ELSEWHERE;
        };
    }

    /** @return {@code true} if the caller still holds the lock and its TTL was extended */
    public boolean renew(UUID attemptId, String sessionId, Duration ttl) {
        Long result = redis.execute(RENEW, List.of(key(attemptId)), sessionId, Long.toString(ttl.toMillis()));
        return result != null && result == 1L;
    }

    /** Releases only if the caller holds the lock. */
    public boolean release(UUID attemptId, String sessionId) {
        Long result = redis.execute(RELEASE, List.of(key(attemptId)), sessionId);
        return result != null && result == 1L;
    }

    /** Unconditional release by a PROCTOR/ADMIN (PRD AUTH-6); the caller audits it. */
    public boolean forceRelease(UUID attemptId) {
        return Boolean.TRUE.equals(redis.delete(key(attemptId)));
    }

    static String key(UUID attemptId) {
        return "attempt:lock:" + attemptId;
    }
}
