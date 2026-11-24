package com.examplatform.assessment.api;

import java.util.Optional;
import java.util.UUID;

/** Paper operations needed by delivery (ARCHITECTURE §2.5). Answer keys never cross this boundary. */
public interface PaperFacade {

    Optional<PaperSummary> summary(UUID paperId);

    /**
     * PRD EXM-4: every FIXED version must be PUBLISHED and every pool satisfiable, counting that no question may
     * appear twice in one attempt (PRD SNP-1). Uses the frozen pools once the paper is frozen.
     */
    PaperValidation validateForPublish(UUID paperId);

    /**
     * Validates, materializes each POOL item's candidate set (AD-14) and freezes the paper. Idempotent: an already
     * frozen paper is returned unchanged.
     *
     * @throws PaperNotPublishableException if validation fails
     */
    PaperSummary freeze(UUID paperId);

    /**
     * Deterministic per-attempt resolution of a FROZEN paper (PRD SNP-1, SNP-2): the same seed always yields the
     * same questions, order and option permutation.
     *
     * @throws IllegalStateException if the paper is not frozen or its frozen pools cannot be satisfied (PRD F2)
     */
    ResolvedPaper resolveForAttempt(UUID paperId, long seed);
}
