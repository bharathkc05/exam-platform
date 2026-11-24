package com.examplatform.shared.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Enforces the named policies of ARCHITECTURE §6.4. When the bucket store is unreachable the policy's fail
 * mode decides: fail-open policies allow the request, fail-closed policies reject it. After a store failure
 * the store is skipped for {@link #OPEN_CIRCUIT} so an outage does not add a connect timeout to every request.
 */
@Component
public class RateLimiter {

    static final Duration OPEN_CIRCUIT = Duration.ofSeconds(5);
    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private final RateLimitBackend backend;
    private final MeterRegistry meters;
    private final Clock clock;
    private volatile Instant skipBackendUntil = Instant.EPOCH;

    RateLimiter(RateLimitBackend backend, MeterRegistry meters, Clock clock) {
        this.backend = backend;
        this.meters = meters;
        this.clock = clock;
    }

    /** Takes one token or throws {@link RateLimitExceededException}. */
    public void check(RateLimitPolicy policy, String subject) {
        Duration wait = tryAcquire(policy, subject);
        if (!wait.isZero()) {
            throw new RateLimitExceededException(policy, wait);
        }
    }

    /** @return {@link Duration#ZERO} if allowed, otherwise the suggested wait before retrying */
    public Duration tryAcquire(RateLimitPolicy policy, String subject) {
        if (clock.instant().isBefore(skipBackendUntil)) {
            return unavailable(policy);
        }
        try {
            RateLimitBackend.Consumption consumption = backend.tryConsume(policy.redisKey(subject), policy);
            if (consumption.consumed()) {
                return Duration.ZERO;
            }
            meters.counter("ratelimit.rejected", "policy", policy.key()).increment();
            return consumption.retryAfter().isZero() ? Duration.ofMillis(1) : consumption.retryAfter();
        } catch (RuntimeException e) {
            skipBackendUntil = clock.instant().plus(OPEN_CIRCUIT);
            meters.counter("ratelimit.backend.errors", "policy", policy.key()).increment();
            log.warn("Rate-limit store unavailable ({}); failing policies per their mode for {}",
                    e.getClass().getSimpleName(), OPEN_CIRCUIT);
            return unavailable(policy);
        }
    }

    private static Duration unavailable(RateLimitPolicy policy) {
        return policy.failOpen() ? Duration.ZERO : OPEN_CIRCUIT;
    }
}
