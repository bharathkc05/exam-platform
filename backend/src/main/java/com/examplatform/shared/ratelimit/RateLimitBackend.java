package com.examplatform.shared.ratelimit;

import java.time.Duration;

/** Token-bucket storage. Implementations throw on infrastructure failure; {@link RateLimiter} applies the fail mode. */
interface RateLimitBackend {

    /** Tries to take one token from the bucket stored under {@code key}. */
    Consumption tryConsume(String key, RateLimitPolicy policy);

    /** @param retryAfter zero when consumed, otherwise the wait until a token is available */
    record Consumption(boolean consumed, Duration retryAfter) {
    }
}
