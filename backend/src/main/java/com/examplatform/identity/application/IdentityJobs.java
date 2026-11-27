package com.examplatform.identity.application;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Leader-elected identity jobs (ARCHITECTURE §7.1): deferred DPDP requests are re-checked hourly (PRD PRV-3). */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class IdentityJobs {

    private final PrivacyService privacy;

    IdentityJobs(PrivacyService privacy) {
        this.privacy = privacy;
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    @SchedulerLock(name = "privacy-deferred-retry", lockAtMostFor = "PT10M")
    void retryDeferred() {
        privacy.retryDeferred();
    }
}
