package com.examplatform.shared.web;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Stored responses for {@code Idempotency-Key} replays ({@code infra.idempotency_keys}, kept 24 h) plus a
 * short-lived Redis marker {@code idem:{userId}:{key}} that rejects a concurrent duplicate while the first
 * request is still running (ARCHITECTURE §5.3, §6.1).
 */
@Component
class IdempotencyStore {

    static final Duration RETENTION = Duration.ofHours(24);
    static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(IdempotencyStore.class);

    record StoredResponse(String requestHash, int statusCode, String responseBody) {
    }

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final Clock clock;

    IdempotencyStore(JdbcClient jdbc, StringRedisTemplate redis, Clock clock) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.clock = clock;
    }

    Optional<StoredResponse> find(UUID userId, String key) {
        return jdbc.sql("""
                        SELECT request_hash, status_code, response_body::text AS body
                          FROM infra.idempotency_keys
                         WHERE user_id = :userId AND key = :key AND created_at >= :since
                        """)
                .param("userId", userId)
                .param("key", key)
                .param("since", utc(clock.instant().minus(RETENTION)))
                .query((rs, n) -> new StoredResponse(rs.getString("request_hash"), rs.getInt("status_code"),
                        rs.getString("body")))
                .optional();
    }

    /** @return {@code false} if another request with the same key is in flight */
    boolean markInProgress(UUID userId, String key) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(marker(userId, key), "1", IN_PROGRESS_TTL));
        } catch (RuntimeException e) {
            // Without Redis, the PK on infra.idempotency_keys still guarantees a single stored outcome.
            log.warn("Idempotency in-progress marker unavailable: {}", e.getClass().getSimpleName());
            return true;
        }
    }

    void clearInProgress(UUID userId, String key) {
        try {
            redis.delete(marker(userId, key));
        } catch (RuntimeException e) {
            log.warn("Could not clear idempotency marker: {}", e.getClass().getSimpleName());
        }
    }

    void save(UUID userId, String key, String requestHash, int statusCode, String responseJson) {
        jdbc.sql("""
                        INSERT INTO infra.idempotency_keys (key, user_id, request_hash, status_code, response_body, created_at)
                        VALUES (:key, :userId, :hash, :status, CAST(:body AS jsonb), :createdAt)
                        ON CONFLICT (user_id, key) DO NOTHING
                        """)
                .param("key", key)
                .param("userId", userId)
                .param("hash", requestHash)
                .param("status", statusCode)
                .param("body", responseJson)
                .param("createdAt", utc(clock.instant()))
                .update();
    }

    @Scheduled(cron = "0 15 * * * *")
    @SchedulerLock(name = "idempotency-keys-cleanup", lockAtMostFor = "PT5M")
    void purgeExpired() {
        jdbc.sql("DELETE FROM infra.idempotency_keys WHERE created_at < :cutoff")
                .param("cutoff", utc(clock.instant().minus(RETENTION)))
                .update();
    }

    private static String marker(UUID userId, String key) {
        return "idem:" + userId + ":" + key;
    }

    private static OffsetDateTime utc(java.time.Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
