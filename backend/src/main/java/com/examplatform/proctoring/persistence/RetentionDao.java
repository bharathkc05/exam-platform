package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Evidence retention bookkeeping (PRD PRV-2, F27): when each exam becomes due and which attempts are purged. */
@Repository
public class RetentionDao {

    public record DueExam(UUID examId, Instant purgeDueAt) {
    }

    private final JdbcClient jdbc;

    public RetentionDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records (or re-records, after a repeated release) when the exam's evidence becomes due for purging. */
    public void schedule(UUID examId, Instant releasedAt, int retentionDays, Instant dueAt) {
        jdbc.sql("""
                        INSERT INTO proctoring.exam_retention (exam_id, released_at, retention_days, purge_due_at)
                        VALUES (:exam, :released, :days, :due)
                        ON CONFLICT (exam_id) DO UPDATE SET released_at = EXCLUDED.released_at,
                               retention_days = EXCLUDED.retention_days, purge_due_at = EXCLUDED.purge_due_at
                        """)
                .param("exam", examId).param("released", utc(releasedAt)).param("days", retentionDays)
                .param("due", utc(dueAt)).update();
    }

    public List<DueExam> due(Instant now) {
        return jdbc.sql("""
                        SELECT exam_id, purge_due_at FROM proctoring.exam_retention
                         WHERE completed_at IS NULL AND purge_due_at <= :now ORDER BY purge_due_at
                        """)
                .param("now", utc(now))
                .query((rs, n) -> new DueExam(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class).toInstant()))
                .list();
    }

    public void complete(UUID examId, Instant now) {
        jdbc.sql("UPDATE proctoring.exam_retention SET completed_at = :now WHERE exam_id = :exam")
                .param("exam", examId).param("now", utc(now)).update();
    }

    public Set<UUID> purgedAttempts(UUID examId) {
        return jdbc.sql("SELECT attempt_id FROM proctoring.attempt_purges WHERE exam_id = :exam")
                .param("exam", examId).query(UUID.class).set();
    }

    public void recordPurge(UUID attemptId, UUID examId, String reason, int objectsDeleted, Instant now) {
        jdbc.sql("""
                        INSERT INTO proctoring.attempt_purges (attempt_id, exam_id, reason, objects_deleted, purged_at)
                        VALUES (:attempt, :exam, :reason, :deleted, :now)
                        ON CONFLICT (attempt_id) DO NOTHING
                        """)
                .param("attempt", attemptId).param("exam", examId).param("reason", reason)
                .param("deleted", objectsDeleted).param("now", utc(now)).update();
    }

    /** Attempts among {@code attemptIds} whose review case is OPEN or IN_REVIEW (F27: purge waits for them). */
    public Set<UUID> withOpenCase(Collection<UUID> attemptIds) {
        if (attemptIds.isEmpty()) {
            return Set.of();
        }
        return jdbc.sql("""
                        SELECT attempt_id FROM proctoring.review_cases
                         WHERE attempt_id IN (:ids) AND status IN ('OPEN', 'IN_REVIEW')
                        """)
                .param("ids", attemptIds).query(UUID.class).set();
    }

    /** Marks the attempt's evidence rows purged (the objects were deleted from storage). */
    public int markEvidencePurged(UUID attemptId, Instant now) {
        return jdbc.sql("UPDATE proctoring.evidence_objects SET purged_at = :now WHERE attempt_id = :attempt AND purged_at IS NULL")
                .param("attempt", attemptId).param("now", utc(now)).update();
    }

    public void setEvidencePurgeAfter(UUID examId, Instant purgeAfter) {
        jdbc.sql("UPDATE proctoring.evidence_objects SET purge_after = :at WHERE exam_id = :exam AND purged_at IS NULL")
                .param("exam", examId).param("at", utc(purgeAfter)).update();
    }

    /** PRD PRV-3: the candidate's own words in raised hands are erased with the account. */
    public int redactCandidateMessages(Collection<UUID> attemptIds) {
        if (attemptIds.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        UPDATE proctoring.proctor_messages SET body = '[erased]'
                         WHERE attempt_id IN (:ids) AND direction = 'CANDIDATE_TO_PROCTOR' AND body <> '[erased]'
                        """)
                .param("ids", attemptIds).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
