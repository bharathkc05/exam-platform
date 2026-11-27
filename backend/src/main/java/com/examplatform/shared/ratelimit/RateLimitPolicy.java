package com.examplatform.shared.ratelimit;

import java.time.Duration;

/**
 * Named rate-limit policies, exactly as listed in ARCHITECTURE §6.4. A token bucket of {@code capacity} tokens
 * refilled greedily with {@code refillTokens} every {@code refillPeriod}. {@code failOpen} decides what happens
 * when Redis is unreachable: saves and telemetry keep working, while auth, access codes, code execution and
 * presigning refuse (PRD F8).
 */
public enum RateLimitPolicy {

    /** NAT-friendly (a whole campus cohort shares one IP); brute force is stopped per email (AUTH-5, M9). */
    LOGIN_IP("login:ip", 100, 60, Duration.ofMinutes(1), false),
    LOGIN_EMAIL("login:email", 5, 5, Duration.ofMinutes(15), false),
    ACCESS_CODE("access-code", 5, 5, Duration.ofMinutes(5), false),
    SAVE("save", 20, 10, Duration.ofSeconds(1), true),
    TELEMETRY("telemetry", 5, 1, Duration.ofSeconds(1), true),
    PRESIGN("presign", 3, 6, Duration.ofMinutes(1), false),
    RUN("run", 1, 1, Duration.ofSeconds(10), false),
    SUBMIT("submit", 1, 1, Duration.ofSeconds(30), false),
    API_DEFAULT("api-default", 50, 50, Duration.ofSeconds(1), true);

    private final String key;
    private final long capacity;
    private final long refillTokens;
    private final Duration refillPeriod;
    private final boolean failOpen;

    RateLimitPolicy(String key, long capacity, long refillTokens, Duration refillPeriod, boolean failOpen) {
        this.key = key;
        this.capacity = capacity;
        this.refillTokens = refillTokens;
        this.refillPeriod = refillPeriod;
        this.failOpen = failOpen;
    }

    public String key() {
        return key;
    }

    public long capacity() {
        return capacity;
    }

    public long refillTokens() {
        return refillTokens;
    }

    public Duration refillPeriod() {
        return refillPeriod;
    }

    public boolean failOpen() {
        return failOpen;
    }

    /** Time for an empty bucket to refill completely; used as the Redis key expiry. */
    public Duration fullRefillTime() {
        long periods = (capacity + refillTokens - 1) / refillTokens;
        return refillPeriod.multipliedBy(periods);
    }

    /** Redis key {@code rl:{policy}:{subject}} (ARCHITECTURE §5.3). */
    public String redisKey(String subject) {
        return "rl:" + key + ":" + subject;
    }
}
