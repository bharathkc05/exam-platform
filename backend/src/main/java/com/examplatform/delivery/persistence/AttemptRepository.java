package com.examplatform.delivery.persistence;

import com.examplatform.delivery.domain.attempt.ExamAttempt;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Attempt aggregates. The scheduler queries lock rows with {@code FOR UPDATE SKIP LOCKED} so every node can run
 * them without double-processing; the transitions themselves still go through the aggregate (invariant 4).
 */
public interface AttemptRepository extends JpaRepository<ExamAttempt, UUID> {

    Optional<ExamAttempt> findByExamIdAndUserId(UUID examId, UUID userId);

    /** PRD PRV-3: every attempt of one user. */
    List<ExamAttempt> findByUserId(UUID userId);

    /** PRD ATT-5: running attempts whose deadline has passed. */
    @Query(value = """
            SELECT * FROM delivery.exam_attempts
             WHERE status = 'IN_PROGRESS' AND deadline_at <= :now
             ORDER BY deadline_at
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<ExamAttempt> lockDueForAutoSubmit(@Param("now") Instant now, @Param("limit") int limit);

    /**
     * PRD ATT-3, F18: running attempts whose section timer ran out before the attempt deadline, once the save grace
     * has passed ({@code graceEnd = now − grace}); sections ending with the attempt are left to auto-submit.
     */
    @Query(value = """
            SELECT * FROM delivery.exam_attempts
             WHERE status = 'IN_PROGRESS' AND section_deadline_at <= :graceEnd AND section_deadline_at < deadline_at
             ORDER BY section_deadline_at
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<ExamAttempt> lockExpiredSections(@Param("graceEnd") Instant graceEnd, @Param("limit") int limit);

    /** PRD GRD-1: claims one attempt for grading or regrading; empty if another node holds it. */
    @Query(value = "SELECT * FROM delivery.exam_attempts WHERE id = :id FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<ExamAttempt> lockForGrading(@Param("id") UUID id);

    /** PRD LIV-4, F15: attempts paused longer than their exam's maxPauseMinutes. */
    @Query(value = """
            SELECT a.* FROM delivery.exam_attempts a
              JOIN delivery.exams e ON e.id = a.exam_id
             WHERE a.status = 'PAUSED_BY_PROCTOR'
               AND a.paused_at + make_interval(mins => e.max_pause_minutes) <= :now
             ORDER BY a.paused_at
             LIMIT :limit
             FOR UPDATE OF a SKIP LOCKED
            """, nativeQuery = true)
    List<ExamAttempt> lockPausedBeyondMax(@Param("now") Instant now, @Param("limit") int limit);
}
