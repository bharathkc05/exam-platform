/**
 * Telemetry ingestion, risk flags, evidence registry, risk scoring, review queue and live proctoring
 * (ARCHITECTURE §2.1). Flags never change scores or attempt state (PRD FLG-4). Owns schema {@code proctoring}.
 */
@ApplicationModule(allowedDependencies = {"shared", "delivery::api", "identity::api"})
package com.examplatform.proctoring;

import org.springframework.modulith.ApplicationModule;
