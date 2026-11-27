package com.examplatform.delivery.api;

import java.time.Instant;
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

    /**
     * Live-proctored exams that are scheduled or open (PRD LIV-1/2): all of them for ADMIN, otherwise those the
     * proctor is assigned to.
     */
    List<LiveExam> liveExams(UUID userId, boolean admin);

    /** A scheduled or open exam with LIVE_PROCTORING; empty otherwise. */
    Optional<LiveExam> liveExam(UUID examId);

    /** PRD PRV-2: days evidence is kept after results release (30..180). */
    Optional<Integer> evidenceRetentionDays(UUID examId);

    /** Every candidate of the exam with their attempt, if started (PRD LIV-2 grid). */
    List<RosterEntry> roster(UUID examId);

    /** Proctor assignments; a {@code null} candidate means the whole exam (PRD LIV-2, LIV-8). */
    List<ProctorCoverage> proctorCoverage(UUID examId);

    /**
     * @param effectiveCloseAt hard close plus the largest accommodation extra time: nobody writes after it
     */
    record LiveExam(UUID examId, String title, String status, Instant entryOpensAt, Instant effectiveCloseAt) {
    }

    /** @param attemptId {@code null} (with {@code state}) until the candidate starts */
    record RosterEntry(UUID candidateId, UUID attemptId, String state) {
    }

    record ProctorCoverage(UUID proctorId, UUID candidateId) {
    }
}
