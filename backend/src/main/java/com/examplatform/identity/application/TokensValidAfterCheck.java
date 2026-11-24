package com.examplatform.identity.application;

import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.shared.security.AccessTokenRevocationCheck;
import com.examplatform.shared.security.CurrentUser;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Rejects access tokens issued before the user's {@code tokensValidAfter} (ARCHITECTURE §6.4.2), so
 * deactivation, role changes and password resets take effect before the 15-minute token expiry (PRD AUTH-7).
 * Cached in Redis {@code user:tva:{userId}} for 1 h and evicted after the committing transaction; without Redis
 * it reads PostgreSQL.
 */
@Component
class TokensValidAfterCheck implements AccessTokenRevocationCheck {

    static final Duration CACHE_TTL = Duration.ofHours(1);
    private static final Logger log = LoggerFactory.getLogger(TokensValidAfterCheck.class);

    private final IdentityQueries queries;
    private final StringRedisTemplate redis;

    TokensValidAfterCheck(IdentityQueries queries, StringRedisTemplate redis) {
        this.queries = queries;
        this.redis = redis;
    }

    @Override
    public boolean isRevoked(CurrentUser user, Instant issuedAt) {
        return tokensValidAfter(user.userId())
                .map(issuedAt::isBefore)
                .orElse(true); // unknown user: never trust the token
    }

    private Optional<Instant> tokensValidAfter(UUID userId) {
        String key = key(userId);
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return Optional.of(Instant.ofEpochMilli(Long.parseLong(cached)));
            }
        } catch (RuntimeException e) {
            log.debug("user:tva cache unavailable: {}", e.getClass().getSimpleName());
        }
        Optional<Instant> fromDb = queries.tokensValidAfter(userId);
        fromDb.ifPresent(tva -> {
            try {
                redis.opsForValue().set(key, Long.toString(tva.toEpochMilli()), CACHE_TTL);
            } catch (RuntimeException e) {
                log.debug("user:tva cache write skipped: {}", e.getClass().getSimpleName());
            }
        });
        return fromDb;
    }

    /** Drops the cached value once the current transaction commits, so the new cutoff applies immediately. */
    void evictAfterCommit(UUID userId) {
        Runnable evict = () -> {
            try {
                redis.delete(key(userId));
            } catch (RuntimeException e) {
                log.warn("Could not evict user:tva for a user; cached value expires within {}", CACHE_TTL);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evict.run();
                }
            });
        } else {
            evict.run();
        }
    }

    private static String key(UUID userId) {
        return "user:tva:" + userId;
    }
}
