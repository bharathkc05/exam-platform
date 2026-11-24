package com.examplatform.shared.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes dedupe markers older than 14 days, which exceeds the retention of every topic consumed by an
 * idempotent consumer, so no redelivery can outlive its marker (ARCHITECTURE §7.1).
 */
@Component
class ProcessedEventsCleanupJob {

    static final Duration RETENTION = Duration.ofDays(14);

    private final JdbcClient jdbc;
    private final Clock clock;

    ProcessedEventsCleanupJob(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(cron = "0 30 2 * * *", zone = "Asia/Kolkata")
    @SchedulerLock(name = "processed-events-cleanup", lockAtMostFor = "PT10M")
    void purge() {
        jdbc.sql("DELETE FROM infra.processed_events WHERE processed_at < :cutoff")
                .param("cutoff", OffsetDateTime.ofInstant(clock.instant().minus(RETENTION), ZoneOffset.UTC))
                .update();
    }
}
