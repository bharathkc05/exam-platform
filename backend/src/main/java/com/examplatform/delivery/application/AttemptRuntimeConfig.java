package com.examplatform.delivery.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Attempt runtime settings.
 *
 * @param minBrowserMajor   oldest Chrome/Edge major version the system check accepts (PRD §5.6 step 1, NFR-9:
 *                          the last two majors); raise it as browsers release
 * @param grievanceContact  who candidates contact about their data, shown in the DPDP notice (PRD §5.6 step 7)
 */
@ConfigurationProperties("app.attempts")
record AttemptRuntimeConfig(
        @DefaultValue("140") int minBrowserMajor,
        @DefaultValue("the platform Grievance Officer via the help desk") String grievanceContact) {
}
