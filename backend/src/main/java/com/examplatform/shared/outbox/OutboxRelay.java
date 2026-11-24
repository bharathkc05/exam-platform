package com.examplatform.shared.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes outbox rows to Kafka in {@code (created_at, id)} order (ARCHITECTURE §3.7, AD-2).
 *
 * <p>Exactly one node relays at a time (ShedLock lease {@code outbox-relay}), so per-key order is preserved.
 * A send failure stops the batch at the failed row; later rows stay unpublished and are retried in order.
 * A crash between send and mark republishes rows, and consumers dedupe via {@link ProcessedEventGuard}.
 */
@Component
public class OutboxRelay {

    static final String LOCK_NAME = "outbox-relay";
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final TypeReference<Map<String, String>> HEADER_MAP = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final LockingTaskExecutor lockingExecutor;
    private final OutboxProperties props;
    private final JsonMapper json;
    private final Clock clock;
    private final Timer publishLatency;

    private Instant backoffUntil = Instant.EPOCH;
    private Duration currentBackoff = Duration.ZERO;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
                       LockingTaskExecutor lockingExecutor, OutboxProperties props, JsonMapper json, Clock clock,
                       MeterRegistry meters) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.lockingExecutor = lockingExecutor;
        this.props = props;
        this.json = json;
        this.clock = clock;
        this.publishLatency = Timer.builder("outbox.publish.latency")
                .description("Time from outbox insert to Kafka acknowledgment")
                .register(meters);
        meters.gauge("outbox.backlog", jdbc, OutboxRelay::backlog);
    }

    /** Drains as leader if the lease is free; otherwise returns immediately. Called by the notification loop. */
    void drainIfLeader() {
        if (clock.instant().isBefore(backoffUntil)) {
            return;
        }
        Instant now = clock.instant();
        Duration lease = props.leaderLease();
        lockingExecutor.executeWithLock((Runnable) this::drainUntilEmpty,
                new LockConfiguration(now, LOCK_NAME, lease, Duration.ZERO));
    }

    private void drainUntilEmpty() {
        // Yield the lease well before it expires so a slow loop never overlaps a new leader.
        Instant yieldAt = clock.instant().plus(props.leaderLease().dividedBy(2));
        while (clock.instant().isBefore(yieldAt)) {
            DrainResult result = drainOnce();
            if (result.failed()) {
                scheduleBackoff();
                return;
            }
            currentBackoff = Duration.ZERO;
            if (result.published() < props.batchSize()) {
                return;
            }
        }
    }

    /** Publishes one batch in one transaction. Visible for integration tests. */
    DrainResult drainOnce() {
        DrainResult result = tx.execute(status -> {
            List<OutboxRow> rows = lockBatch();
            if (rows.isEmpty()) {
                return new DrainResult(0, false);
            }
            List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(rows.size());
            for (OutboxRow row : rows) {
                sends.add(send(row));
            }
            int published = 0;
            boolean failed = false;
            for (int i = 0; i < rows.size(); i++) {
                try {
                    sends.get(i).get(props.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
                    published++;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    failed = true;
                    break;
                } catch (ExecutionException | TimeoutException e) {
                    recordFailure(rows.get(i), e);
                    failed = true;
                    break;
                }
            }
            markPublished(rows.subList(0, published));
            return new DrainResult(published, failed);
        });
        return result == null ? new DrainResult(0, true) : result;
    }

    private List<OutboxRow> lockBatch() {
        return jdbc.sql("""
                        SELECT id, created_at, topic, message_key, payload::text AS payload, headers::text AS headers
                          FROM infra.outbox_events
                         WHERE published_at IS NULL
                         ORDER BY created_at, id
                         LIMIT :limit
                           FOR UPDATE
                        """)
                .param("limit", props.batchSize())
                .query((rs, n) -> new OutboxRow(
                        rs.getObject("id", java.util.UUID.class),
                        rs.getObject("created_at", java.time.OffsetDateTime.class),
                        rs.getString("topic"),
                        rs.getString("message_key"),
                        rs.getString("payload"),
                        json.readValue(rs.getString("headers"), HEADER_MAP)))
                .list();
    }

    private CompletableFuture<SendResult<String, String>> send(OutboxRow row) {
        var record = new ProducerRecord<String, String>(row.topic(), row.messageKey(), row.payload());
        row.headers().forEach((k, v) -> record.headers().add(new RecordHeader(k, v.getBytes(StandardCharsets.UTF_8))));
        try {
            return kafka.send(record);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void markPublished(List<OutboxRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        jdbc.sql("""
                        UPDATE infra.outbox_events
                           SET published_at = clock_timestamp(), publish_attempts = publish_attempts + 1, last_error = NULL
                         WHERE id IN (:ids) AND created_at BETWEEN :from AND :to
                        """)
                .param("ids", rows.stream().map(OutboxRow::id).toList())
                .param("from", rows.getFirst().createdAt())
                .param("to", rows.getLast().createdAt())
                .update();
        for (OutboxRow row : rows) {
            publishLatency.record(Duration.between(row.createdAt().toInstant(), now));
        }
    }

    private void recordFailure(OutboxRow row, Exception e) {
        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
        String message = cause.getClass().getSimpleName() + ": " + cause.getMessage();
        log.warn("Outbox publish failed for row {} on topic {}: {}", row.id(), row.topic(), message);
        jdbc.sql("""
                        UPDATE infra.outbox_events
                           SET publish_attempts = publish_attempts + 1, last_error = :error
                         WHERE id = :id AND created_at = :createdAt
                        """)
                .param("error", message.length() > 1000 ? message.substring(0, 1000) : message)
                .param("id", row.id())
                .param("createdAt", row.createdAt())
                .update();
    }

    private void scheduleBackoff() {
        currentBackoff = currentBackoff.isZero()
                ? Duration.ofSeconds(1)
                : min(currentBackoff.multipliedBy(2), props.maxBackoff());
        backoffUntil = clock.instant().plus(currentBackoff);
    }

    private static double backlog(JdbcClient jdbc) {
        try {
            Long count = jdbc.sql("SELECT count(*) FROM infra.outbox_events WHERE published_at IS NULL")
                    .query(Long.class).single();
            return count == null ? 0 : count;
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    record DrainResult(int published, boolean failed) {
    }
}
