package com.examplatform.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.support.IntegrationTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class RateLimiterIT extends IntegrationTestSupport {

    @Autowired RateLimiter limiter;

    @Test
    @DisplayName("AUTH-5: 5 login attempts per email per 15 min, then rejected with Retry-After")
    void loginEmailLimit() {
        String subject = "user-" + UUID.randomUUID() + "@example.test";
        for (int i = 0; i < 5; i++) {
            limiter.check(RateLimitPolicy.LOGIN_EMAIL, subject);
        }
        assertThatThrownBy(() -> limiter.check(RateLimitPolicy.LOGIN_EMAIL, subject))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        e -> assertThat(e.retryAfterSeconds()).isPositive());
    }

    @Test
    @DisplayName("NFR-6: buckets are independent per subject")
    void independentSubjects() {
        String a = "a-" + UUID.randomUUID();
        String b = "b-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            limiter.check(RateLimitPolicy.ACCESS_CODE, a);
        }
        assertThat(limiter.tryAcquire(RateLimitPolicy.ACCESS_CODE, a)).isPositive();
        assertThat(limiter.tryAcquire(RateLimitPolicy.ACCESS_CODE, b)).isZero();
    }
}
