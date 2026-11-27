package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The evidence registry (PRD EVD-1, LIV-7): references to objects uploaded straight to MinIO. */
@Repository
public class EvidenceDao {

    public record EvidenceRow(UUID id, UUID attemptId, UUID examId, UUID flagId, String kind, String objectKey,
                              int sizeBytes, Instant uploadedAt) {
    }

    private final JdbcClient jdbc;

    public EvidenceDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false when the object is already registered (a retried confirmation) */
    public boolean insert(EvidenceRow e) {
        return jdbc.sql("""
                        INSERT INTO proctoring.evidence_objects (id, attempt_id, exam_id, flag_id, kind, object_key, size_bytes, uploaded_at)
                        VALUES (:id, :attempt, :exam, :flag, :kind, :key, :size, :at)
                        ON CONFLICT (object_key) DO NOTHING
                        """)
                .param("id", e.id()).param("attempt", e.attemptId()).param("exam", e.examId()).param("flag", e.flagId())
                .param("kind", e.kind()).param("key", e.objectKey()).param("size", e.sizeBytes())
                .param("at", OffsetDateTime.ofInstant(e.uploadedAt(), ZoneOffset.UTC))
                .update() == 1;
    }

    public Optional<EvidenceRow> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id AND purged_at IS NULL").param("id", id).query(EvidenceDao::row).optional();
    }

    public Optional<EvidenceRow> findByKey(String key) {
        return jdbc.sql(SELECT + " WHERE object_key = :key").param("key", key).query(EvidenceDao::row).optional();
    }

    public List<EvidenceRow> forAttempt(UUID attemptId) {
        return jdbc.sql(SELECT + " WHERE attempt_id = :attempt AND purged_at IS NULL ORDER BY uploaded_at DESC")
                .param("attempt", attemptId).query(EvidenceDao::row).list();
    }

    /** Export view (PRD PRV-3): every evidence row of the attempt, purged ones included, without object keys. */
    public record EvidenceListing(String kind, Instant uploadedAt, boolean purged) {
    }

    public List<EvidenceListing> forAttemptIncludingPurged(UUID attemptId) {
        return jdbc.sql("""
                        SELECT kind, uploaded_at, purged_at IS NOT NULL AS purged FROM proctoring.evidence_objects
                         WHERE attempt_id = :attempt ORDER BY uploaded_at
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new EvidenceListing(rs.getString("kind"),
                        rs.getObject("uploaded_at", OffsetDateTime.class).toInstant(), rs.getBoolean("purged")))
                .list();
    }

    private static final String SELECT =
            "SELECT id, attempt_id, exam_id, flag_id, kind, object_key, size_bytes, uploaded_at FROM proctoring.evidence_objects";

    private static EvidenceRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new EvidenceRow(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class),
                rs.getObject("exam_id", UUID.class), rs.getObject("flag_id", UUID.class), rs.getString("kind"),
                rs.getString("object_key"), rs.getInt("size_bytes"), rs.getObject("uploaded_at", OffsetDateTime.class).toInstant());
    }
}
