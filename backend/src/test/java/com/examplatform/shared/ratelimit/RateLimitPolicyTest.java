package com.examplatform.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RateLimitPolicyTest {

    @ParameterizedTest(name = "{0}: capacity {1}, +{2} per {3}s, failOpen={4}")
    @CsvSource({
            "LOGIN_IP,     10, 10,  60, false",
            "LOGIN_EMAIL,   5,  5, 900, false",
            "ACCESS_CODE,   5,  5, 300, false",
            "SAVE,         20, 10,   1, true",
            "TELEMETRY,     5,  1,   1, true",
            "PRESIGN,       3,  6,  60, false",
            "RUN,           1,  1,  10, false",
            "SUBMIT,        1,  1,  30, false",
            "API_DEFAULT,  50, 50,   1, true"
    })
    @DisplayName("NFR-6 / ARCH §6.4: policies match the documented limits and fail modes")
    void matchesDocumentedTable(RateLimitPolicy policy, long capacity, long refill, long periodSeconds, boolean failOpen) {
        assertThat(policy.capacity()).isEqualTo(capacity);
        assertThat(policy.refillTokens()).isEqualTo(refill);
        assertThat(policy.refillPeriod()).isEqualTo(Duration.ofSeconds(periodSeconds));
        assertThat(policy.failOpen()).isEqualTo(failOpen);
    }
}
