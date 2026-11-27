package com.examplatform.proctoring.persistence;

import com.examplatform.proctoring.domain.ReviewCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ReviewCaseRepository extends JpaRepository<ReviewCase, UUID> {

    Optional<ReviewCase> findByAttemptId(UUID attemptId);

    /** REV-4: claimed cases idle since before {@code cutoff}. */
    @Query("select c from ReviewCase c where c.status = com.examplatform.proctoring.domain.ReviewCase.Status.IN_REVIEW"
            + " and c.lastActivityAt <= :cutoff")
    List<ReviewCase> findStaleClaims(Instant cutoff);
}
