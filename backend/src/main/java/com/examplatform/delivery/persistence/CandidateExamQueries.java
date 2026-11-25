package com.examplatform.delivery.persistence;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** A candidate's own exams with requirements and accommodation (PRD §6.1 step 1). */
@Repository
public class CandidateExamQueries {

    public record MyExamRow(UUID attemptId, UUID examId, String title, String instructions, String examStatus,
                            String attemptStatus, Instant entryOpensAt, Instant entryClosesAt, Instant hardCloseAt,
                            int durationSeconds, boolean accessCodeRequired, List<String> capabilities,
                            boolean spotlightEnabled, int extraSeconds, boolean accessibilityMode) {
    }

    private final JdbcClient jdbc;

    public CandidateExamQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<MyExamRow> forCandidate(UUID userId) {
        return jdbc.sql("""
                        SELECT a.id AS attempt_id, e.id AS exam_id, e.title, e.instructions, e.status AS exam_status,
                               a.status AS attempt_status, e.entry_opens_at, e.entry_closes_at, e.hard_close_at,
                               e.duration_seconds, e.access_code_hash IS NOT NULL AS access_code_required,
                               e.capabilities, e.spotlight_enabled,
                               coalesce(c.extra_time_seconds, 0) AS extra_seconds,
                               coalesce(c.accessibility_mode, false) AS accessibility_mode
                          FROM delivery.exam_attempts a
                          JOIN delivery.exams e ON e.id = a.exam_id
                          LEFT JOIN delivery.exam_candidates c ON c.exam_id = a.exam_id AND c.user_id = a.user_id
                         WHERE a.user_id = :user AND e.status <> 'DRAFT'
                         ORDER BY e.entry_opens_at DESC
                        """)
                .param("user", userId)
                .query((rs, n) -> new MyExamRow(
                        rs.getObject("attempt_id", UUID.class),
                        rs.getObject("exam_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("instructions"),
                        rs.getString("exam_status"),
                        rs.getString("attempt_status"),
                        rs.getObject("entry_opens_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("entry_closes_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("hard_close_at", OffsetDateTime.class).toInstant(),
                        rs.getInt("duration_seconds"),
                        rs.getBoolean("access_code_required"),
                        strings(rs.getArray("capabilities")),
                        rs.getBoolean("spotlight_enabled"),
                        rs.getInt("extra_seconds"),
                        rs.getBoolean("accessibility_mode")))
                .list();
    }

    private static List<String> strings(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        try {
            return List.of((String[]) array.getArray());
        } finally {
            array.free();
        }
    }
}
