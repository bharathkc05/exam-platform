/**
 * Code Run/Submit, Judge0 integration, final evaluation, editor telemetry/replay and similarity (P3,
 * ARCHITECTURE §2.1). Exposes no synchronous API. Owns schema {@code execution}.
 */
@ApplicationModule(allowedDependencies = {"shared", "delivery::api", "assessment::execution"})
package com.examplatform.execution;

import org.springframework.modulith.ApplicationModule;
