package com.examplatform.delivery.application;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Attempt timers on every node (ARCHITECTURE §7.1): {@code FOR UPDATE SKIP LOCKED} plus {@code @Version} make
 * leader election unnecessary, and a restarted node catches overdue attempts on its first tick (PRD F7).
 * {@code app.jobs.enabled=false} switches them off for tests that drive {@link AttemptTimekeeper} directly.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class AttemptJobs {

    private final AttemptTimekeeper timekeeper;
    private final GradingOrchestrator grading;
    private final Clock clock;

    AttemptJobs(AttemptTimekeeper timekeeper, GradingOrchestrator grading, Clock clock) {
        this.timekeeper = timekeeper;
        this.grading = grading;
        this.clock = clock;
    }

    /** PRD GRD-1: catches attempts whose lifecycle event arrived inside the save grace, or was missed. */
    @Scheduled(fixedDelayString = "PT5S", initialDelayString = "PT8S")
    void gradingSweep() {
        grading.gradeDue(clock.instant());
    }

    /** PRD ATT-5, NFR-4: within 5 s of the deadline. */
    @Scheduled(fixedDelayString = "PT2S", initialDelayString = "PT5S")
    void autoSubmit() {
        timekeeper.autoSubmitDue(clock.instant());
    }

    @Scheduled(fixedDelayString = "PT2S", initialDelayString = "PT6S")
    void sectionExpiry() {
        timekeeper.expireSections(clock.instant());
    }

    @Scheduled(fixedDelayString = "PT5S", initialDelayString = "PT7S")
    void autoResume() {
        timekeeper.autoResume(clock.instant());
    }
}
