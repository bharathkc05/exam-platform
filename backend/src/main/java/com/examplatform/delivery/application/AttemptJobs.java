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
    private final Clock clock;

    AttemptJobs(AttemptTimekeeper timekeeper, Clock clock) {
        this.timekeeper = timekeeper;
        this.clock = clock;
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
