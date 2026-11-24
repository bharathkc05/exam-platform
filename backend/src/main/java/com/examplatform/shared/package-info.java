/**
 * Shared kernel (ARCHITECTURE §2.1, AD-6): integration-event contracts, outbox, Kafka/Redis/S3 infrastructure,
 * WebSocket fan-out, rate limiting, security and web primitives. Declared OPEN so every module may use its
 * sub-packages; it must never depend on a business module.
 */
@ApplicationModule(type = ApplicationModule.Type.OPEN)
package com.examplatform.shared;

import org.springframework.modulith.ApplicationModule;
