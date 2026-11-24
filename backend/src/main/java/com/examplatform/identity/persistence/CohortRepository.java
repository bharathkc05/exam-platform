package com.examplatform.identity.persistence;

import com.examplatform.identity.domain.Cohort;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface CohortRepository extends JpaRepository<Cohort, UUID> {

    boolean existsByCode(String code);

    List<Cohort> findAllByCodeIn(Collection<String> codes);

    /**
     * Removes a user from every cohort (PRD USR-3: cohorts hold STUDENTs only). Leaves the persistence context
     * intact so callers can keep modifying loaded aggregates in the same transaction; callers must not have
     * Cohort aggregates loaded.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = "DELETE FROM identity.cohort_members WHERE user_id = :userId", nativeQuery = true)
    int removeMemberFromAll(UUID userId);
}
