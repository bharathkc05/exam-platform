package com.examplatform.delivery.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Attempt creation and paper snapshots (PRD SNP-1..3, EXM-6). Creating a NOT_STARTED attempt is not a state
 * transition; every transition goes through the ExamAttempt aggregate (invariant 4, M5).
 */
@Repository
public class AttemptSnapshotDao {

    /** Attempt statuses that keep an exam from closing (PRD RES-5: terminal = graded or never started). */
    static final Set<String> BLOCKING_CLOSE = Set.of(
            "IN_PROGRESS", "PAUSED_BY_PROCTOR", "SUBMITTED", "AUTO_SUBMITTED", "TERMINATED", "GRADING");

    public record AttemptRef(UUID attemptId, UUID userId) {
    }

    public record Failure(UUID attemptId, UUID userId, String reason, int failures, Instant lastFailedAt) {
    }

    public record SnapshotRow(UUID attemptId, UUID examId, long seed, String content, Instant generatedAt) {
    }

    private final JdbcClient jdbc;

    public AttemptSnapshotDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the candidate's NOT_STARTED attempt unless it exists; returns whether it was created. */
    public boolean createAttempt(UUID attemptId, UUID examId, UUID userId, Instant now) {
        return jdbc.sql("""
                        INSERT INTO delivery.exam_attempts (id, exam_id, user_id, status, created_at)
                        VALUES (:id, :exam, :user, 'NOT_STARTED', :now)
                        ON CONFLICT (exam_id, user_id) DO NOTHING
                        """)
                .param("id", attemptId).param("exam", examId).param("user", userId).param("now", utc(now))
                .update() == 1;
    }

    /** On unpublish: attempts that never left NOT_STARTED and have no snapshot are discarded. */
    public int deleteUntouchedAttempts(UUID examId) {
        return jdbc.sql("""
                        DELETE FROM delivery.exam_attempts a
                         WHERE a.exam_id = :exam AND a.status = 'NOT_STARTED'
                           AND NOT EXISTS (SELECT 1 FROM delivery.paper_snapshots s WHERE s.attempt_id = a.id)
                        """)
                .param("exam", examId).update();
    }

    /** Attempts that still need a snapshot and have no recorded failure awaiting an examiner retry. */
    public List<AttemptRef> attemptsNeedingSnapshot(UUID examId, int limit) {
        return jdbc.sql("""
                        SELECT a.id, a.user_id FROM delivery.exam_attempts a
                         WHERE a.exam_id = :exam
                           AND NOT EXISTS (SELECT 1 FROM delivery.paper_snapshots s WHERE s.attempt_id = a.id)
                           AND NOT EXISTS (SELECT 1 FROM delivery.snapshot_failures f WHERE f.attempt_id = a.id)
                         ORDER BY a.id
                         LIMIT :limit
                        """)
                .param("exam", examId).param("limit", limit)
                .query((rs, n) -> new AttemptRef(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)))
                .list();
    }

    /** Idempotent: an existing snapshot is never replaced (PRD SNP-3). */
    public boolean insertSnapshot(UUID attemptId, UUID examId, long seed, String contentJson, Instant now) {
        return jdbc.sql("""
                        INSERT INTO delivery.paper_snapshots (attempt_id, exam_id, seed, content, generated_at)
                        VALUES (:attempt, :exam, :seed, CAST(:content AS jsonb), :now)
                        ON CONFLICT (attempt_id) DO NOTHING
                        """)
                .param("attempt", attemptId).param("exam", examId).param("seed", seed)
                .param("content", contentJson).param("now", utc(now))
                .update() == 1;
    }

    public Optional<SnapshotRow> snapshot(UUID attemptId) {
        return jdbc.sql("""
                        SELECT attempt_id, exam_id, seed, content::text AS content, generated_at
                          FROM delivery.paper_snapshots WHERE attempt_id = :attempt
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new SnapshotRow(rs.getObject("attempt_id", UUID.class),
                        rs.getObject("exam_id", UUID.class), rs.getLong("seed"), rs.getString("content"),
                        rs.getObject("generated_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /** All snapshots of an exam (dashboard statistics per paper item and question version, PRD RES-3). */
    public List<SnapshotRow> snapshotsForExam(UUID examId) {
        return jdbc.sql("""
                        SELECT attempt_id, exam_id, seed, content::text AS content, generated_at
                          FROM delivery.paper_snapshots WHERE exam_id = :exam
                        """)
                .param("exam", examId)
                .query((rs, n) -> new SnapshotRow(rs.getObject("attempt_id", UUID.class),
                        rs.getObject("exam_id", UUID.class), rs.getLong("seed"), rs.getString("content"),
                        rs.getObject("generated_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    public void recordFailure(UUID attemptId, UUID examId, String reason, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.snapshot_failures (attempt_id, exam_id, reason, failures, last_failed_at)
                        VALUES (:attempt, :exam, :reason, 1, :now)
                        ON CONFLICT (attempt_id) DO UPDATE
                           SET reason = EXCLUDED.reason, failures = snapshot_failures.failures + 1,
                               last_failed_at = EXCLUDED.last_failed_at
                        """)
                .param("attempt", attemptId).param("exam", examId)
                .param("reason", reason.length() > 500 ? reason.substring(0, 500) : reason)
                .param("now", utc(now)).update();
    }

    public List<Failure> failures(UUID examId) {
        return jdbc.sql("""
                        SELECT f.attempt_id, a.user_id, f.reason, f.failures, f.last_failed_at
                          FROM delivery.snapshot_failures f
                          JOIN delivery.exam_attempts a ON a.id = f.attempt_id
                         WHERE f.exam_id = :exam ORDER BY f.last_failed_at
                        """)
                .param("exam", examId)
                .query((rs, n) -> new Failure(rs.getObject("attempt_id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getString("reason"), rs.getInt("failures"),
                        rs.getObject("last_failed_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** PRD SNP-3: the examiner's retry clears the failures so the job tries those candidates again. */
    public int clearFailures(UUID examId) {
        return jdbc.sql("DELETE FROM delivery.snapshot_failures WHERE exam_id = :exam").param("exam", examId).update();
    }

    public int attemptCount(UUID examId) {
        return jdbc.sql("SELECT count(*) FROM delivery.exam_attempts WHERE exam_id = :exam")
                .param("exam", examId).query(Integer.class).single();
    }

    public int snapshotCount(UUID examId) {
        return jdbc.sql("SELECT count(*) FROM delivery.paper_snapshots WHERE exam_id = :exam")
                .param("exam", examId).query(Integer.class).single();
    }

    /** PRD RES-5: whether any attempt of the exam is still in progress or not yet graded. */
    public boolean hasUnfinishedAttempts(UUID examId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery.exam_attempts WHERE exam_id = :exam AND status IN (:statuses))")
                .param("exam", examId).param("statuses", BLOCKING_CLOSE).query(Boolean.class).single();
    }

    /** PRD RES-1 AFTER_REVIEW: whether any attempt is withheld by an unresolved review case. */
    public boolean hasReviewHolds(UUID examId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery.exam_attempts WHERE exam_id = :exam AND review_hold)")
                .param("exam", examId).query(Boolean.class).single();
    }

    /** Whether the candidate's attempt has left NOT_STARTED/READY (PRD ACC-4). */
    public boolean attemptStarted(UUID examId, UUID userId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM delivery.exam_attempts
                                        WHERE exam_id = :exam AND user_id = :user
                                          AND status NOT IN ('NOT_STARTED', 'READY'))
                        """)
                .param("exam", examId).param("user", userId).query(Boolean.class).single();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
