/**
 * Hash-chained, append-only audit log: writer, query and chain verification (PRD AUD-1/2, AD-11). Written only
 * by the audit-writer consumer. Owns schema {@code audit}.
 */
@ApplicationModule(allowedDependencies = {"shared"})
package com.examplatform.audit;

import org.springframework.modulith.ApplicationModule;
