package com.examplatform.shared.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Relay tuning (AD-2).
 *
 * @param relayEnabled   whether this node participates in leader election for the relay
 * @param batchSize      rows per drain transaction
 * @param pollInterval   fallback poll when no NOTIFY arrives
 * @param leaderLease    ShedLock lease; a drain loop yields well before it expires
 * @param sendTimeout    max wait for one Kafka acknowledgment
 * @param maxBackoff     cap of the exponential backoff after a failed publish
 */
@ConfigurationProperties("app.outbox")
public record OutboxProperties(
        @DefaultValue("true") boolean relayEnabled,
        @DefaultValue("500") int batchSize,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("10s") Duration leaderLease,
        @DefaultValue("8s") Duration sendTimeout,
        @DefaultValue("30s") Duration maxBackoff) {
}
