package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Risk aggregate rows, review notes and the review queue read model (PRD FLG-3, REV-2, REV-3, RES-3). */
@Repository
public class ReviewDao {

    public record Risk(UUID attemptId, UUID examId, int score, String band, int criticalCount) {
    }

    public record QueueRow(UUID caseId, UUID attemptId, UUID examId, String status, String band, int flagCount,
                           int score, Instant submittedAt, UUID claimedBy, boolean escalated, String outcome,
                           Instant createdAt) {
    }

    public record NoteRow(UUID id, UUID authorId, String kind, String body, Instant at) {
    }

    public record Filter(Collection<UUID> examIds, String status, String band, String code, UUID assignee, int limit) {
    }

    private final JdbcClient jdbc;

    public ReviewDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void upsertRisk(UUID attemptId, UUID examId, int score, String band, int critical, Instant now) {
        jdbc.sql("""
                        INSERT INTO proctoring.attempt_risk (attempt_id, exam_id, score, band, critical_count, updated_at)
                        VALUES (:attempt, :exam, :score, :band, :critical, :now)
                        ON CONFLICT (attempt_id) DO UPDATE
                           SET score = EXCLUDED.score, band = EXCLUDED.band, critical_count = EXCLUDED.critical_count,
                               updated_at = EXCLUDED.updated_at, version = attempt_risk.version + 1
                        """)
                .param("attempt", attemptId).param("exam", examId).param("score", score).param("band", band)
                .param("critical", critical).param("now", utc(now)).update();
    }

    public Optional<Risk> risk(UUID attemptId) {
        return jdbc.sql("SELECT attempt_id, exam_id, score, band, critical_count FROM proctoring.attempt_risk WHERE attempt_id = :a")
                .param("a", attemptId)
                .query((rs, n) -> new Risk(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4), rs.getInt(5)))
                .optional();
    }

    /** REV-3: notes, escalations and decisions on a case, oldest first. */
    public void insertNote(UUID id, UUID caseId, UUID authorId, String kind, String body, Instant now) {
        jdbc.sql("""
                        INSERT INTO proctoring.review_notes (id, case_id, author_id, kind, body, created_at)
                        VALUES (:id, :case, :author, :kind, :body, :now)
                        """)
                .param("id", id).param("case", caseId).param("author", authorId).param("kind", kind)
                .param("body", body).param("now", utc(now)).update();
    }

    public List<NoteRow> notes(UUID caseId) {
        return jdbc.sql("SELECT id, author_id, kind, body, created_at FROM proctoring.review_notes WHERE case_id = :c ORDER BY created_at, id")
                .param("c", caseId)
                .query((rs, n) -> new NoteRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getObject(5, OffsetDateTime.class).toInstant()))
                .list();
    }

    /** REV-2: HIGH first, then more flags, then earlier submission; filters by exam, status, band, code, assignee. */
    public List<QueueRow> queue(Filter f) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id, c.attempt_id, c.exam_id, c.status, c.band, c.flag_count, coalesce(r.score, 0) AS score,
                       c.submitted_at, c.claimed_by, c.escalated, c.outcome, c.created_at
                  FROM proctoring.review_cases c
                  LEFT JOIN proctoring.attempt_risk r ON r.attempt_id = c.attempt_id
                 WHERE true
                """);
        Map<String, Object> params = new HashMap<>();
        if (f.examIds() != null) {
            if (f.examIds().isEmpty()) {
                return List.of();
            }
            sql.append(" AND c.exam_id IN (:exams)");
            params.put("exams", f.examIds());
        }
        if (f.status() != null) {
            sql.append(" AND c.status = :status");
            params.put("status", f.status());
        }
        if (f.band() != null) {
            sql.append(" AND c.band = :band");
            params.put("band", f.band());
        }
        if (f.assignee() != null) {
            sql.append(" AND c.claimed_by = :assignee");
            params.put("assignee", f.assignee());
        }
        if (f.code() != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM proctoring.risk_flags x WHERE x.attempt_id = c.attempt_id AND x.code = :code AND NOT x.dismissed)");
            params.put("code", f.code());
        }
        sql.append("""
                 ORDER BY CASE c.band WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 ELSE 2 END, c.flag_count DESC,
                          c.submitted_at ASC NULLS LAST, c.created_at
                 LIMIT :limit
                """);
        params.put("limit", f.limit());
        return jdbc.sql(sql.toString()).params(params)
                .query((rs, n) -> new QueueRow(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class),
                        rs.getObject("exam_id", UUID.class), rs.getString("status"), rs.getString("band"),
                        rs.getInt("flag_count"), rs.getInt("score"), instant(rs.getObject("submitted_at", OffsetDateTime.class)),
                        rs.getObject("claimed_by", UUID.class), rs.getBoolean("escalated"), rs.getString("outcome"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** RES-3 review progress: cases per status and attempts per risk band. */
    public Map<String, Long> casesByStatus(UUID examId) {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("SELECT status, count(*) FROM proctoring.review_cases WHERE exam_id = :e GROUP BY status")
                .param("e", examId).query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    public Map<String, Long> attemptsByBand(UUID examId) {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("SELECT band, count(*) FROM proctoring.attempt_risk WHERE exam_id = :e GROUP BY band")
                .param("e", examId).query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        return counts;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
