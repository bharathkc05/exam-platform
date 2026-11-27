package com.examplatform.proctoring.application;

import java.time.Clock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Leader-elected proctoring jobs (ARCHITECTURE §7.1): HeartbeatMonitor every 5 s, the review claim timeout every
 * minute and the daily evidence purge. {@code app.jobs.enabled=false} switches them off for tests that drive them directly.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class ProctoringJobs {

    private final HeartbeatMonitor heartbeats;
    private final ReviewService reviews;
    private final RetentionService retention;
    private final Clock clock;

    ProctoringJobs(HeartbeatMonitor heartbeats, ReviewService reviews, RetentionService retention, Clock clock) {
        this.heartbeats = heartbeats;
        this.reviews = reviews;
        this.retention = retention;
        this.clock = clock;
    }

    /** PRD PRV-2: the daily evidence purge at 03:00 IST (ARCHITECTURE §7.1). */
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Kolkata")
    @SchedulerLock(name = "retention-purge", lockAtMostFor = "PT2H")
    void retentionPurge() {
        retention.purgeDue();
    }

    @Scheduled(fixedDelayString = "PT5S", initialDelayString = "PT15S")
    @SchedulerLock(name = "heartbeat-monitor", lockAtMostFor = "PT1M")
    void heartbeatMonitor() {
        heartbeats.scan(clock.instant());
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT30S")
    @SchedulerLock(name = "review-claim-timeout", lockAtMostFor = "PT5M")
    void claimTimeout() {
        reviews.releaseStaleClaims(clock.instant());
    }
}
