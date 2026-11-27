package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.ProctoringCapability;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabledCapabilities proctoring capabilities this deployment offers (AD-20); exams asking for any other are
 *                            rejected. Deferred AI proctoring and evidence snapshots stay off until they ship.
 */
@ConfigurationProperties("app.platform")
record DeliveryConfig(
        @DefaultValue({"LOCKDOWN", "SCREEN_SHARE_REQUIRED", "WEBCAM_REQUIRED", "LIVE_PROCTORING"})
        Set<ProctoringCapability> enabledCapabilities) {

    DeliveryConfig {
        enabledCapabilities = Set.copyOf(enabledCapabilities);
    }
}
