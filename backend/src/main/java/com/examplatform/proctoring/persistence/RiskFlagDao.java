package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Risk flag rows (PRD FLG-1, REV-6). Client inserts are idempotent per (attempt, batchId, clientSeq). */
@Repository
public class RiskFlagDao {

    public record NewFlag(UUID id, UUID attemptId, UUID examId, String code, String severity, int weight,
                          String source, UUID batchId, Integer clientSeq, Instant clientTime, Instant receivedAt,
                          long durationMs, int occurrences, String detailsJson) {
    }

    public record FlagRow(UUID id, UUID attemptId, UUID examId, String code, String severity, int weight, String source,
                          Instant clientTime, Instant receivedAt, long durationMs, int occurrences, String detailsJson,
                          boolean evidenceMissing, boolean dismissed, UUID dismissedBy, String dismissedReason) {
    }

    public record CodeCount(String code, long flags, long occurrences) {
    }

    private static final String COLUMNS = """
            id, attempt_id, exam_id, code, severity, weight, source, client_time, received_at, duration_ms, occurrences,
            details::text AS details, evidence_missing, dismissed, dismissed_by, dismissed_reason
            """;

    private final JdbcClient jdbc;

    public RiskFlagDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return whether the row is new; a retried batch inserts nothing (PRD LCK-8, ARCHITECTURE §6.2) */
    public boolean insert(NewFlag f) {
        return jdbc.sql("""
                        INSERT INTO proctoring.risk_flags (id, attempt_id, exam_id, code, severity, weight, source, batch_id,
                                                           client_seq, client_time, received_at, duration_ms, occurrences,
                                                           details)
                        VALUES (:id, :attempt, :exam, :code, :severity, :weight, :source, :batch, :seq, :clientTime,
                                :receivedAt, :duration, :occurrences, CAST(:details AS jsonb))
                        ON CONFLICT (attempt_id, batch_id, client_seq) DO NOTHING
                        """)
                .param("id", f.id()).param("attempt", f.attemptId()).param("exam", f.examId())
                .param("code", f.code()).param("severity", f.severity()).param("weight", f.weight())
                .param("source", f.source()).param("batch", f.batchId()).param("seq", f.clientSeq())
                .param("clientTime", utc(f.clientTime())).param("receivedAt", utc(f.receivedAt()))
                .param("duration", (int) Math.min(Integer.MAX_VALUE, f.durationMs()))
                .param("occurrences", f.occurrences()).param("details", f.detailsJson())
                .update() == 1;
    }

    /** The attempt's flags in time order (review timeline, REV-3; risk recomputation, FLG-3). */
    public List<FlagRow> forAttempt(UUID attemptId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM proctoring.risk_flags WHERE attempt_id = :attempt ORDER BY received_at, id")
                .param("attempt", attemptId).query((rs, n) -> row(rs)).list();
    }

    public Optional<FlagRow> find(UUID flagId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM proctoring.risk_flags WHERE id = :id")
                .param("id", flagId).query((rs, n) -> row(rs)).optional();
    }

    /** REV-6: excluded from the score, kept for the audit trail. @return whether it was not yet dismissed */
    public boolean dismiss(UUID flagId, UUID actorId, String reason) {
        return jdbc.sql("""
                        UPDATE proctoring.risk_flags SET dismissed = true, dismissed_by = :actor, dismissed_reason = :reason
                         WHERE id = :id AND NOT dismissed
                        """)
                .param("id", flagId).param("actor", actorId).param("reason", reason).update() == 1;
    }

    /** HEARTBEAT_LOST is raised once per silence: the latest such flag, if any (FLG-2). */
    public Optional<Instant> latest(UUID attemptId, String code) {
        return jdbc.sql("SELECT max(received_at) FROM proctoring.risk_flags WHERE attempt_id = :attempt AND code = :code")
                .param("attempt", attemptId).param("code", code)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject(1, OffsetDateTime.class);
                    return at == null ? null : at.toInstant();
                })
                .optional();
    }

    /** RES-3 flag summary: non-dismissed flags per code. */
    public List<CodeCount> countsByCode(UUID examId) {
        return jdbc.sql("""
                        SELECT code, count(*) AS flags, coalesce(sum(occurrences), 0) AS occurrences
                          FROM proctoring.risk_flags WHERE exam_id = :exam AND NOT dismissed
                         GROUP BY code ORDER BY flags DESC, code
                        """)
                .param("exam", examId)
                .query((rs, n) -> new CodeCount(rs.getString("code"), rs.getLong("flags"), rs.getLong("occurrences")))
                .list();
    }

    private static FlagRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        OffsetDateTime clientTime = rs.getObject("client_time", OffsetDateTime.class);
        return new FlagRow(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class),
                rs.getObject("exam_id", UUID.class), rs.getString("code"), rs.getString("severity"), rs.getInt("weight"),
                rs.getString("source"), clientTime == null ? null : clientTime.toInstant(),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(), rs.getLong("duration_ms"),
                rs.getInt("occurrences"), rs.getString("details"), rs.getBoolean("evidence_missing"),
                rs.getBoolean("dismissed"), rs.getObject("dismissed_by", UUID.class), rs.getString("dismissed_reason"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
