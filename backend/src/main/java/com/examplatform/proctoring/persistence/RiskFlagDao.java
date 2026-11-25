package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Risk flag rows (PRD FLG-1). Inserts are idempotent per (attempt, batchId, clientSeq). */
@Repository
public class RiskFlagDao {

    public record NewFlag(UUID id, UUID attemptId, UUID examId, String code, String severity, int weight,
                          String source, UUID batchId, Integer clientSeq, Instant clientTime, Instant receivedAt,
                          long durationMs, int occurrences, String detailsJson) {
    }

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

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
