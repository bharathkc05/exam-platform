package com.examplatform.shared.ratelimit;

import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import java.time.Duration;
import org.springframework.http.HttpStatus;

/** Rendered as 429 problem+json with a {@code Retry-After} header. */
public class RateLimitExceededException extends ApiException {

    private static final long serialVersionUID = 1L;

    private final transient Duration retryAfter;

    public RateLimitExceededException(RateLimitPolicy policy, Duration retryAfter) {
        super(HttpStatus.TOO_MANY_REQUESTS, ErrorCodes.RATE_LIMITED, "Rate limit '" + policy.key() + "' exceeded");
        this.retryAfter = retryAfter;
    }

    /** Whole seconds to wait, rounded up, at least 1. */
    public long retryAfterSeconds() {
        long seconds = (retryAfter.toMillis() + 999) / 1000;
        return Math.max(1, seconds);
    }
}
