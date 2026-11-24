package com.examplatform.identity.api;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/** Cohort membership for exam eligibility (ARCHITECTURE §2.5, PRD USR-3, EXM-1). */
public interface CohortFacade {

    /**
     * Candidates who belong to any of the given cohorts and can sit an exam (STUDENT, INVITED or ACTIVE).
     * Used by delivery to materialize eligibility at publish.
     */
    Set<UUID> members(Collection<UUID> cohortIds);
}
