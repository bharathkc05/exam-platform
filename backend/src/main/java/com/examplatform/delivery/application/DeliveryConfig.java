package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.PlatformPhase;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param phase the delivered platform phase (PRD §4); capabilities of later phases are rejected until it is raised
 */
@ConfigurationProperties("app.platform")
record DeliveryConfig(@DefaultValue("P1") PlatformPhase phase) {
}
