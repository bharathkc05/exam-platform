package com.examplatform.delivery.application;

import com.examplatform.delivery.persistence.DeliveryMetricsDao;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Exam-day gauges (PRD NFR-11, ARCHITECTURE §7.4): {@code exam.attempts.active{state}} and
 * {@code snapshot.job.progress{kind=generated|pending|failed}}. Values are read on scrape and cached for
 * {@link #MAX_AGE}, so two Prometheus scrapes per node cost at most one round of counts. Every node reports the
 * same cluster-wide value; dashboards take {@code max} across instances.
 */
@Component
class DeliveryMetrics {

    static final Duration MAX_AGE = Duration.ofSeconds(10);
    private static final Logger log = LoggerFactory.getLogger(DeliveryMetrics.class);

    private final DeliveryMetricsDao dao;
    private final Clock clock;
    private Values cached = new Values(Map.of(), new DeliveryMetricsDao.SnapshotProgress(0, 0, 0), Instant.EPOCH);

    DeliveryMetrics(DeliveryMetricsDao dao, MeterRegistry meters, Clock clock) {
        this.dao = dao;
        this.clock = clock;
        for (String state : new String[] {"IN_PROGRESS", "PAUSED_BY_PROCTOR"}) {
            gauge(meters, "exam.attempts.active", "state", state, v -> v.attempts().getOrDefault(state, 0L));
        }
        gauge(meters, "snapshot.job.progress", "kind", "generated", v -> v.snapshots().generated());
        gauge(meters, "snapshot.job.progress", "kind", "pending", v -> v.snapshots().pending());
        gauge(meters, "snapshot.job.progress", "kind", "failed", v -> v.snapshots().failed());
    }

    private void gauge(MeterRegistry meters, String name, String tag, String value, ToDoubleFunction<Values> f) {
        Gauge.builder(name, this, m -> f.applyAsDouble(m.current())).tag(tag, value).register(meters);
    }

    synchronized Values current() {
        Instant now = clock.instant();
        if (Duration.between(cached.readAt(), now).compareTo(MAX_AGE) >= 0) {
            try {
                cached = new Values(dao.liveAttemptsByState(), dao.snapshotProgress(), now);
            } catch (RuntimeException e) {
                // Keep the last values; a database outage shows up in the health and save-error metrics instead.
                log.debug("Delivery gauges not refreshed: {}", e.toString());
            }
        }
        return cached;
    }

    record Values(Map<String, Long> attempts, DeliveryMetricsDao.SnapshotProgress snapshots, Instant readAt) {
        Values {
            attempts = Map.copyOf(attempts);
        }
    }
}
