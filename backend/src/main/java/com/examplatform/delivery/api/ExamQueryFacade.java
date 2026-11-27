package com.examplatform.delivery.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Exam reads for other modules (ARCHITECTURE §2.5): authorization of reviewers and proctors. IDs and DTOs only. */
public interface ExamQueryFacade {

    /** Exam owner (creator or co-owner, PRD §2). */
    boolean isOwner(UUID examId, UUID userId);

    /** Proctor assigned to the whole exam, or to this candidate ({@code candidateId} may be null for "any"). */
    boolean isAssignedProctor(UUID examId, UUID proctorId, UUID candidateId);

    /** Exams the user owns (EXAMINER) or is assigned to (PROCTOR): the default scope of the review queue. */
    List<UUID> examsAccessibleTo(UUID userId);

    Optional<String> title(UUID examId);
}
