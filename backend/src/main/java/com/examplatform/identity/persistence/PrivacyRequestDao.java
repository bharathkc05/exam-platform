package com.examplatform.identity.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * DPDP data-principal requests (PRD PRV-3). Status changes are guarded by the expected current status, so a late or
 * duplicated report from proctoring cannot move a request backwards.
 */
@Repository
public class PrivacyRequestDao {

    public record RequestRow(UUID id, UUID userId, String kind, String status, String deferralReason,
                             String exportObjectKey, Instant requestedAt, Instant dueAt, Instant completedAt) {
    }

    private static final String SELECT = """
            SELECT id, user_id, kind, status, deferral_reason, export_object_key, requested_at, due_at, completed_at
              FROM identity.privacy_requests
            """;

    private final JdbcClient jdbc;

    public PrivacyRequestDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false when the user already has an open request of this kind */
    public boolean insert(UUID id, UUID userId, String kind, Instant now, Instant dueAt) {
        return jdbc.sql("""
                        INSERT INTO identity.privacy_requests (id, user_id, kind, status, modules_pending, requested_at, due_at)
                        VALUES (:id, :user, :kind, 'IN_PROGRESS', ARRAY['proctoring'], :now, :due)
                        ON CONFLICT DO NOTHING
                        """)
                .param("id", id).param("user", userId).param("kind", kind).param("now", utc(now)).param("due", utc(dueAt))
                .update() == 1;
    }

    public Optional<RequestRow> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(PrivacyRequestDao::row).optional();
    }

    public List<RequestRow> forUser(UUID userId) {
        return jdbc.sql(SELECT + " WHERE user_id = :user ORDER BY requested_at DESC").param("user", userId)
                .query(PrivacyRequestDao::row).list();
    }

    /** Open requests first (closest due date first), then the 100 most recent completed ones. */
    public List<RequestRow> adminList() {
        return jdbc.sql("""
                        (SELECT id, user_id, kind, status, deferral_reason, export_object_key, requested_at, due_at, completed_at
                           FROM identity.privacy_requests WHERE status <> 'COMPLETED' ORDER BY due_at)
                        UNION ALL
                        (SELECT id, user_id, kind, status, deferral_reason, export_object_key, requested_at, due_at, completed_at
                           FROM identity.privacy_requests WHERE status = 'COMPLETED' ORDER BY completed_at DESC LIMIT 100)
                        """)
                .query(PrivacyRequestDao::row).list();
    }

    public List<RequestRow> deferred() {
        return jdbc.sql(SELECT + " WHERE status = 'DEFERRED' ORDER BY due_at").query(PrivacyRequestDao::row).list();
    }

    public boolean defer(UUID id, String reason) {
        return jdbc.sql("""
                        UPDATE identity.privacy_requests SET status = 'DEFERRED', deferral_reason = :reason, version = version + 1
                         WHERE id = :id AND status = 'IN_PROGRESS'
                        """)
                .param("id", id).param("reason", reason).update() == 1;
    }

    public boolean retry(UUID id) {
        return jdbc.sql("""
                        UPDATE identity.privacy_requests SET status = 'IN_PROGRESS', version = version + 1
                         WHERE id = :id AND status = 'DEFERRED'
                        """)
                .param("id", id).update() == 1;
    }

    public boolean complete(UUID id, String exportKey, Instant now) {
        return jdbc.sql("""
                        UPDATE identity.privacy_requests
                           SET status = 'COMPLETED', deferral_reason = NULL, modules_pending = '{}',
                               export_object_key = :key, completed_at = :now, version = version + 1
                         WHERE id = :id AND status = 'IN_PROGRESS'
                        """)
                .param("id", id).param("key", exportKey).param("now", utc(now)).update() == 1;
    }

    private static RequestRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        OffsetDateTime completed = rs.getObject("completed_at", OffsetDateTime.class);
        return new RequestRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("kind"),
                rs.getString("status"), rs.getString("deferral_reason"), rs.getString("export_object_key"),
                rs.getObject("requested_at", OffsetDateTime.class).toInstant(),
                rs.getObject("due_at", OffsetDateTime.class).toInstant(), completed == null ? null : completed.toInstant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
