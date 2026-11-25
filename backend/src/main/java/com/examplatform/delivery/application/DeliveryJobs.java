package com.examplatform.delivery.application;

import java.time.Clock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Leader-elected delivery jobs (ARCHITECTURE §7.1): the snapshot job every minute and the exam clock every 15 s.
 * {@code app.jobs.enabled=false} switches them off, e.g. for tests that drive them explicitly.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class DeliveryJobs {

    private final SnapshotService snapshots;
    private final ExamLifecycleService lifecycle;
    private final Clock clock;

    DeliveryJobs(SnapshotService snapshots, ExamLifecycleService lifecycle, Clock clock) {
        this.snapshots = snapshots;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT20S")
    @SchedulerLock(name = "snapshot-job", lockAtMostFor = "PT10M")
    void snapshotJob() {
        snapshots.generateDue(clock.instant());
    }

    @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT10S")
    @SchedulerLock(name = "exam-clock", lockAtMostFor = "PT1M")
    void examClock() {
        lifecycle.tick(clock.instant());
    }
}
