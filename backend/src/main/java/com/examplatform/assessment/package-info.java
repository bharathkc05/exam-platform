/**
 * Question banks, versioned questions, validators, papers, pool freeze, grading strategies and regrade
 * overrides (ARCHITECTURE §2.1, AD-5). Answer keys and hidden tests never leave this module. Owns schema
 * {@code assessment}.
 */
@ApplicationModule(allowedDependencies = {"shared"})
package com.examplatform.assessment;

import org.springframework.modulith.ApplicationModule;
