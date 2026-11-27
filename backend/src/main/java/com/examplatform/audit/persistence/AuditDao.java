package com.examplatform.audit.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code audit.audit_logs} and {@code audit.chain_head}, written with JdbcClient (AD-16). Insert and read only. */
@Repository
public class AuditDao {

    public record Head(long lastSeq, byte[] lastHash) {
    }

    public record Row(long seq, UUID eventId, Instant occurredAt, Instant recordedAt, UUID actorId, String actorRole,
                      String action, String targetType, UUID targetId, UUID examId, UUID attemptId, String ip,
                      String reason, String detailsJson, byte[] prevHash, byte[] hash) {
    }

    public record Filter(UUID examId, UUID actorId, UUID targetId, String action, Instant from, Instant to,
                         Long beforeSeq, int limit) {
    }

    private static final String COLUMNS = """
            seq, event_id, occurred_at, recorded_at, actor_id, actor_role, action, target_type, target_id, exam_id,
            attempt_id, host(ip) AS ip, reason, details::text AS details, prev_hash, hash
            """;

    private final JdbcClient jdbc;

    public AuditDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the chain head for the rest of the transaction; serializes appends (AD-11). */
    public Head lockHead() {
        return jdbc.sql("SELECT last_seq, last_hash FROM audit.chain_head WHERE id = 1 FOR UPDATE")
                .query((rs, n) -> new Head(rs.getLong(1), rs.getBytes(2))).single();
    }

    public Head head() {
        return jdbc.sql("SELECT last_seq, last_hash FROM audit.chain_head WHERE id = 1")
                .query((rs, n) -> new Head(rs.getLong(1), rs.getBytes(2))).single();
    }

    public void insert(Row r) {
        jdbc.sql("""
                        INSERT INTO audit.audit_logs (seq, event_id, occurred_at, recorded_at, actor_id, actor_role, action,
                                                      target_type, target_id, exam_id, attempt_id, ip, reason, details,
                                                      prev_hash, hash)
                        VALUES (:seq, :event, :occurred, :recorded, :actor, :role, :action, :targetType, :target, :exam,
                                :attempt, CAST(:ip AS inet), :reason, CAST(:details AS jsonb), :prev, :hash)
                        """)
                .param("seq", r.seq()).param("event", r.eventId()).param("occurred", utc(r.occurredAt()))
                .param("recorded", utc(r.recordedAt())).param("actor", r.actorId()).param("role", r.actorRole())
                .param("action", r.action()).param("targetType", r.targetType()).param("target", r.targetId())
                .param("exam", r.examId()).param("attempt", r.attemptId()).param("ip", r.ip())
                .param("reason", r.reason()).param("details", r.detailsJson()).param("prev", r.prevHash())
                .param("hash", r.hash())
                .update();
    }

    public void advanceHead(long seq, byte[] hash) {
        jdbc.sql("UPDATE audit.chain_head SET last_seq = :seq, last_hash = :hash WHERE id = 1")
                .param("seq", seq).param("hash", hash).update();
    }

    /** Rows with {@code seq > afterSeq} in chain order (verification walks the chain in pages). */
    public List<Row> page(long afterSeq, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM audit.audit_logs WHERE seq > :after ORDER BY seq LIMIT :limit")
                .param("after", afterSeq).param("limit", limit)
                .query((rs, n) -> row(rs)).list();
    }

    /** Newest first, keyset-paginated by seq. */
    public List<Row> search(Filter f) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM audit.audit_logs WHERE true");
        Map<String, Object> params = new HashMap<>();
        if (f.examId() != null) {
            sql.append(" AND exam_id = :exam");
            params.put("exam", f.examId());
        }
        if (f.actorId() != null) {
            sql.append(" AND actor_id = :actor");
            params.put("actor", f.actorId());
        }
        if (f.targetId() != null) {
            sql.append(" AND target_id = :target");
            params.put("target", f.targetId());
        }
        if (f.action() != null) {
            sql.append(" AND action = :action");
            params.put("action", f.action());
        }
        if (f.from() != null) {
            sql.append(" AND recorded_at >= :from");
            params.put("from", utc(f.from()));
        }
        if (f.to() != null) {
            sql.append(" AND recorded_at < :to");
            params.put("to", utc(f.to()));
        }
        if (f.beforeSeq() != null) {
            sql.append(" AND seq < :before");
            params.put("before", f.beforeSeq());
        }
        sql.append(" ORDER BY seq DESC LIMIT :limit");
        params.put("limit", f.limit());
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> row(rs)).list();
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getLong("seq"), rs.getObject("event_id", UUID.class),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                rs.getObject("recorded_at", OffsetDateTime.class).toInstant(), rs.getObject("actor_id", UUID.class),
                rs.getString("actor_role"), rs.getString("action"), rs.getString("target_type"),
                rs.getObject("target_id", UUID.class), rs.getObject("exam_id", UUID.class),
                rs.getObject("attempt_id", UUID.class), rs.getString("ip"), rs.getString("reason"),
                rs.getString("details"), rs.getBytes("prev_hash"), rs.getBytes("hash"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
