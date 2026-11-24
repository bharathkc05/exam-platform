package com.examplatform.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import testsupport.MutableClock;

class RateLimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final AtomicInteger backendCalls = new AtomicInteger();

    private RateLimiter limiter(RateLimitBackend backend) {
        return new RateLimiter(backend, new SimpleMeterRegistry(), clock);
    }

    private final RateLimitBackend unavailable = (key, policy) -> {
        backendCalls.incrementAndGet();
        throw new IllegalStateException("redis down");
    };

    @Test
    @DisplayName("F8 / ARCH §6.4: with Redis down, save and telemetry fail open")
    void failOpenPolicies() {
        RateLimiter limiter = limiter(unavailable);
        assertThat(limiter.tryAcquire(RateLimitPolicy.SAVE, "a1")).isZero();
        assertThat(limiter.tryAcquire(RateLimitPolicy.TELEMETRY, "a1")).isZero();
        assertThat(limiter.tryAcquire(RateLimitPolicy.API_DEFAULT, "u1")).isZero();
    }

    @Test
    @DisplayName("F8 / ARCH §6.4: with Redis down, login, access code, run, submit and presign fail closed")
    void failClosedPolicies() {
        RateLimiter limiter = limiter(unavailable);
        for (RateLimitPolicy policy : new RateLimitPolicy[] {RateLimitPolicy.LOGIN_IP, RateLimitPolicy.LOGIN_EMAIL,
                RateLimitPolicy.ACCESS_CODE, RateLimitPolicy.RUN, RateLimitPolicy.SUBMIT, RateLimitPolicy.PRESIGN}) {
            assertThatThrownBy(() -> limiter.check(policy, "s"))
                    .isInstanceOf(RateLimitExceededException.class);
        }
    }

    @Test
    @DisplayName("F8: after a store failure the store is skipped for 5 s, then retried")
    void circuitOpensThenRetries() {
        RateLimiter limiter = limiter(unavailable);
        limiter.tryAcquire(RateLimitPolicy.SAVE, "a1");
        limiter.tryAcquire(RateLimitPolicy.SAVE, "a1");
        assertThat(backendCalls).hasValue(1);

        clock.advance(RateLimiter.OPEN_CIRCUIT);
        limiter.tryAcquire(RateLimitPolicy.SAVE, "a1");
        assertThat(backendCalls).hasValue(2);
    }

    @Test
    @DisplayName("NFR-6: a rejected request reports a positive Retry-After")
    void rejectionCarriesRetryAfter() {
        RateLimiter limiter = limiter((key, policy) -> new RateLimitBackend.Consumption(false, Duration.ofMillis(2500)));
        assertThatThrownBy(() -> limiter.check(RateLimitPolicy.SAVE, "a1"))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        e -> assertThat(e.retryAfterSeconds()).isEqualTo(3));
    }

    @Test
    @DisplayName("ARCH §5.3: buckets are keyed rl:{policy}:{subject}")
    void redisKeyFormat() {
        StringBuilder seen = new StringBuilder();
        limiter((key, policy) -> {
            seen.append(key);
            return new RateLimitBackend.Consumption(true, Duration.ZERO);
        }).check(RateLimitPolicy.SAVE, "attempt-42");
        assertThat(seen).hasToString("rl:save:attempt-42");
    }
}
