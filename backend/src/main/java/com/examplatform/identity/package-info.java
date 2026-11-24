/**
 * Users, roles, cohorts, authentication, tokens, invites, default accommodations and DPDP requests
 * (ARCHITECTURE §2.1). Owns schema {@code identity}.
 */
@ApplicationModule(allowedDependencies = {"shared"})
package com.examplatform.identity;

import org.springframework.modulith.ApplicationModule;
