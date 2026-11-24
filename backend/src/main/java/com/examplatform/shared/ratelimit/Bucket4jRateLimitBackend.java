package com.examplatform.shared.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bucket4j buckets in Redis, using compare-and-swap over a dedicated Lettuce connection. The connection is
 * opened lazily so the application can start (and fail open/closed per policy) while Redis is down; Lettuce
 * reconnects an established connection on its own.
 */
@Component
class Bucket4jRateLimitBackend implements RateLimitBackend, DisposableBean {

    private final RedisClient client;
    private final Map<RateLimitPolicy, BucketConfiguration> configurations = new EnumMap<>(RateLimitPolicy.class);
    private StatefulRedisConnection<String, byte[]> connection;
    private ProxyManager<String> proxyManager;

    Bucket4jRateLimitBackend(@Value("${spring.data.redis.host}") String host,
                             @Value("${spring.data.redis.port}") int port,
                             @Value("${spring.data.redis.password:}") String password) {
        RedisURI.Builder uri = RedisURI.builder().withHost(host).withPort(port).withTimeout(Duration.ofSeconds(2));
        if (!password.isEmpty()) {
            uri.withPassword(password.toCharArray());
        }
        this.client = RedisClient.create(uri.build());
        for (RateLimitPolicy policy : RateLimitPolicy.values()) {
            configurations.put(policy, BucketConfiguration.builder()
                    .addLimit(Bandwidth.builder()
                            .capacity(policy.capacity())
                            .refillGreedy(policy.refillTokens(), policy.refillPeriod())
                            .build())
                    .build());
        }
    }

    @Override
    public Consumption tryConsume(String key, RateLimitPolicy policy) {
        BucketConfiguration configuration = configurations.get(policy);
        ConsumptionProbe probe = proxyManager().builder()
                .build(key, () -> configuration)
                .tryConsumeAndReturnRemaining(1);
        return probe.isConsumed()
                ? new Consumption(true, Duration.ZERO)
                : new Consumption(false, Duration.ofNanos(probe.getNanosToWaitForRefill()));
    }

    private synchronized ProxyManager<String> proxyManager() {
        if (proxyManager == null) {
            connection = client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
            proxyManager = Bucket4jLettuce.casBasedBuilder(connection)
                    .expirationAfterWrite(ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                            Duration.ofSeconds(10)))
                    .build();
        }
        return proxyManager;
    }

    @Override
    public synchronized void destroy() {
        if (connection != null) {
            connection.close();
        }
        client.shutdown();
    }
}
