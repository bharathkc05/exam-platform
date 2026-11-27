package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Risk band and the latest active flag per attempt for the live grid (PRD LIV-2 tiles). */
@Repository
public class LiveDao {

    public record TileRisk(UUID attemptId, String band, int score, String lastFlagCode, Instant lastFlagAt) {
    }

    private final JdbcClient jdbc;

    public LiveDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<TileRisk> risks(UUID examId) {
        return jdbc.sql("""
                        SELECT r.attempt_id, r.band, r.score, f.code, f.received_at
                          FROM proctoring.attempt_risk r
                          LEFT JOIN LATERAL (SELECT x.code, x.received_at FROM proctoring.risk_flags x
                                              WHERE x.attempt_id = r.attempt_id AND NOT x.dismissed
                                              ORDER BY x.received_at DESC LIMIT 1) f ON true
                         WHERE r.exam_id = :exam
                        """)
                .param("exam", examId)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject("received_at", OffsetDateTime.class);
                    return new TileRisk(rs.getObject("attempt_id", UUID.class), rs.getString("band"), rs.getInt("score"),
                            rs.getString("code"), at == null ? null : at.toInstant());
                })
                .list();
    }
}
