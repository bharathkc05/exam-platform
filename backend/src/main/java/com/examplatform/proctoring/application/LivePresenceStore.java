package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.LiveIdentity;
import com.examplatform.proctoring.domain.LivePresence;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * SFU presence per exam in {@code live:exam:{examId}} (ARCHITECTURE §5.3): a hash from participant identity
 * ({@code c:{attemptId}} or {@code s:{userId}}) to {@link LivePresence} JSON, expiring a day after the exam's
 * effective close. Live streaming is best-effort (LIV-6): when Redis is down, tiles show "unknown" rather than fail.
 */
@Component
class LivePresenceStore {

    private static final Logger log = LoggerFactory.getLogger(LivePresenceStore.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    LivePresenceStore(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    static String key(UUID examId) {
        return "live:exam:" + examId;
    }

    /** @return presence by identity, empty when Redis is unavailable (tiles then show "unknown") */
    Optional<Map<String, LivePresence>> all(UUID examId) {
        try {
            Map<String, LivePresence> result = new HashMap<>();
            redis.<String, String>opsForHash().entries(key(examId))
                    .forEach((field, value) -> result.put(field, json.readValue(value, LivePresence.class)));
            return Optional.of(result);
        } catch (RuntimeException e) {
            log.warn("live presence unavailable for exam {} ({})", examId, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Applies one SFU change. Read-modify-write without a lock: a participant's webhooks come from one SFU node in
     * order and {@link LivePresence#apply} ignores stale ones; a rare lost update only affects a best-effort tile.
     *
     * @return the presence after the change, empty when Redis is unavailable
     */
    Optional<LivePresence> apply(UUID examId, LiveIdentity who, LivePresence.Change change, Instant at,
                                 Instant expiresAt) {
        try {
            var hash = redis.<String, String>opsForHash();
            String current = hash.get(key(examId), who.value());
            LivePresence before = current == null ? LivePresence.NONE : json.readValue(current, LivePresence.class);
            LivePresence after = before.apply(change, at);
            if (!after.equals(before)) {
                hash.put(key(examId), who.value(), json.writeValueAsString(after));
                redis.expireAt(key(examId), expiresAt);
            }
            return Optional.of(after);
        } catch (RuntimeException e) {
            log.warn("live presence write skipped for exam {} ({})", examId, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
