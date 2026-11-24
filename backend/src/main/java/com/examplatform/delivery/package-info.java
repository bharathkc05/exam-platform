/**
 * Exams, eligibility, capabilities, accommodations, snapshots, system check, consent, attempts and their state
 * machine, timers, autosave, grading orchestration and results (ARCHITECTURE §2.1, AD-5). Owns schema
 * {@code delivery}.
 */
@ApplicationModule(allowedDependencies = {"shared", "identity::api", "assessment::api"})
package com.examplatform.delivery;

import org.springframework.modulith.ApplicationModule;
