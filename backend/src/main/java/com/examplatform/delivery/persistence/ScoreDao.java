package com.examplatform.delivery.persistence;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Item scores, score history, grading queue, regrade targets and late answers (PRD GRD-*, RES-*, SAV-5). */
@Repository
public class ScoreDao {

    public record ItemScoreRow(String itemKey, String status, BigDecimal awarded, BigDecimal maxMarks,
                               String explanation, UUID overrideId) {
    }

    public record AttemptScoreRow(UUID attemptId, UUID userId, String status, BigDecimal totalScore,
                                  boolean reviewHold, boolean invalidated, Instant submittedAt, String receiptId) {
    }

    public record ExamItemScore(UUID attemptId, String itemKey, BigDecimal awarded, BigDecimal maxMarks) {
    }

    public record LateAnswer(UUID id, UUID attemptId, UUID userId, String itemKey, long clientSeq, String payload,
                             Instant receivedAt, String decision, UUID decidedBy, Instant decidedAt) {
    }

    public record HistoryRow(BigDecimal oldTotal, BigDecimal newTotal, String reason, UUID actorId, Instant at) {
    }

    private final JdbcClient jdbc;

    public ScoreDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- grading --------------------------------------------------------------------------------------------

    /**
     * Ended attempts ready for grading. An attempt auto-submitted at its deadline waits until {@code deadline + grace}
     * so in-flight saves still land (PRD SAV-5; ARCHITECTURE M5 note).
     */
    public List<UUID> dueForGrading(Instant now, Duration grace, int limit) {
        return jdbc.sql("""
                        SELECT id FROM delivery.exam_attempts
                         WHERE status IN ('SUBMITTED', 'AUTO_SUBMITTED', 'TERMINATED')
                           AND (status <> 'AUTO_SUBMITTED' OR submitted_at < deadline_at
                                OR deadline_at + make_interval(secs => :grace) <= :now)
                         ORDER BY submitted_at
                         LIMIT :limit
                        """)
                .param("grace", grace.toSeconds()).param("now", utc(now)).param("limit", limit)
                .query(UUID.class).list();
    }

    public void upsertItemScore(UUID attemptId, ItemScoreRow row, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.item_scores (attempt_id, item_key, status, awarded, max_marks, explanation,
                                                          override_id, graded_at)
                        VALUES (:attempt, :item, :status, :awarded, :max, :explanation, :override, :now)
                        ON CONFLICT (attempt_id, item_key) DO UPDATE
                           SET status = EXCLUDED.status, awarded = EXCLUDED.awarded, max_marks = EXCLUDED.max_marks,
                               explanation = EXCLUDED.explanation, override_id = EXCLUDED.override_id,
                               graded_at = EXCLUDED.graded_at
                        """)
                .param("attempt", attemptId).param("item", row.itemKey()).param("status", row.status())
                .param("awarded", row.awarded()).param("max", row.maxMarks()).param("explanation", row.explanation())
                .param("override", row.overrideId()).param("now", utc(now))
                .update();
    }

    public void insertHistory(UUID id, UUID attemptId, BigDecimal oldTotal, BigDecimal newTotal, String reason,
                              UUID actorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.score_history (id, attempt_id, old_total, new_total, reason, actor_id, created_at)
                        VALUES (:id, :attempt, :old, :new, :reason, :actor, :now)
                        """)
                .param("id", id).param("attempt", attemptId).param("old", oldTotal).param("new", newTotal)
                .param("reason", reason).param("actor", actorId).param("now", utc(now))
                .update();
    }

    public List<ItemScoreRow> itemScores(UUID attemptId) {
        return jdbc.sql("""
                        SELECT item_key, status, awarded, max_marks, explanation, override_id
                          FROM delivery.item_scores WHERE attempt_id = :attempt ORDER BY item_key
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new ItemScoreRow(rs.getString("item_key"), rs.getString("status"),
                        rs.getBigDecimal("awarded"), rs.getBigDecimal("max_marks"), rs.getString("explanation"),
                        rs.getObject("override_id", UUID.class)))
                .list();
    }

    public List<HistoryRow> history(UUID attemptId) {
        return jdbc.sql("""
                        SELECT old_total, new_total, reason, actor_id, created_at FROM delivery.score_history
                         WHERE attempt_id = :attempt ORDER BY created_at, id
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new HistoryRow(rs.getBigDecimal("old_total"), rs.getBigDecimal("new_total"),
                        rs.getString("reason"), rs.getObject("actor_id", UUID.class),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** GRD-6: GRADED attempts whose snapshot serves the given question version through the given paper item. */
    public List<UUID> gradedAttemptsServing(UUID examId, UUID paperItemId, UUID questionVersionId) {
        return jdbc.sql("""
                        SELECT a.id FROM delivery.exam_attempts a
                          JOIN delivery.paper_snapshots s ON s.attempt_id = a.id
                         WHERE a.exam_id = :exam AND a.status = 'GRADED'
                           AND jsonb_path_exists(s.content,
                                 '$.sections[*].items[*] ? (@.paperItemId == $p && @.questionVersionId == $q)',
                                 jsonb_build_object('p', CAST(:item AS text), 'q', CAST(:question AS text)))
                         ORDER BY a.id
                        """)
                .param("exam", examId).param("item", paperItemId.toString())
                .param("question", questionVersionId.toString())
                .query(UUID.class).list();
    }

    // ---- results ---------------------------------------------------------------------------------------------

    public List<AttemptScoreRow> attemptScores(UUID examId) {
        return jdbc.sql("""
                        SELECT id, user_id, status, total_score, review_hold, invalidated, submitted_at, receipt_id
                          FROM delivery.exam_attempts WHERE exam_id = :exam ORDER BY id
                        """)
                .param("exam", examId)
                .query((rs, n) -> new AttemptScoreRow(rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getString("status"), rs.getBigDecimal("total_score"),
                        rs.getBoolean("review_hold"), rs.getBoolean("invalidated"),
                        instant(rs.getObject("submitted_at", OffsetDateTime.class)), rs.getString("receipt_id")))
                .list();
    }

    public List<ExamItemScore> examItemScores(UUID examId) {
        return jdbc.sql("""
                        SELECT i.attempt_id, i.item_key, i.awarded, i.max_marks
                          FROM delivery.item_scores i JOIN delivery.exam_attempts a ON a.id = i.attempt_id
                         WHERE a.exam_id = :exam AND a.status = 'GRADED' AND i.status = 'SCORED'
                        """)
                .param("exam", examId)
                .query((rs, n) -> new ExamItemScore(rs.getObject("attempt_id", UUID.class), rs.getString("item_key"),
                        rs.getBigDecimal("awarded"), rs.getBigDecimal("max_marks")))
                .list();
    }

    // ---- late answers (PRD SAV-5) ----------------------------------------------------------------------------

    public List<LateAnswer> lateAnswers(UUID examId) {
        return jdbc.sql(LATE_SELECT + " WHERE a.exam_id = :exam ORDER BY l.received_at")
                .param("exam", examId).query((rs, n) -> late(rs)).list();
    }

    public Optional<LateAnswer> lateAnswer(UUID lateId) {
        return jdbc.sql(LATE_SELECT + " WHERE l.id = :id").param("id", lateId).query((rs, n) -> late(rs)).optional();
    }

    /** @return whether the late answer was still PENDING */
    public boolean decideLate(UUID lateId, String decision, UUID actorId, Instant now) {
        return jdbc.sql("""
                        UPDATE delivery.late_answer_submissions SET decision = :decision, decided_by = :actor, decided_at = :now
                         WHERE id = :id AND decision = 'PENDING'
                        """)
                .param("decision", decision).param("actor", actorId).param("now", utc(now)).param("id", lateId)
                .update() == 1;
    }

    /** An accepted late answer becomes the item's answer if it is newer than the stored one. */
    public boolean applyAcceptedLateAnswer(UUID attemptId, String itemKey, UUID paperItemId, long clientSeq,
                                           String payloadJson, boolean answered, Instant now) {
        return jdbc.sql("""
                        INSERT INTO delivery.answers (attempt_id, item_key, paper_item_id, client_seq, payload, answered, updated_at)
                        VALUES (:attempt, :item, :paperItem, :seq, CAST(:payload AS jsonb), :answered, :now)
                        ON CONFLICT (attempt_id, item_key) DO UPDATE
                           SET client_seq = EXCLUDED.client_seq, payload = EXCLUDED.payload, answered = EXCLUDED.answered,
                               updated_at = EXCLUDED.updated_at
                         WHERE answers.client_seq < EXCLUDED.client_seq
                        """)
                .param("attempt", attemptId).param("item", itemKey).param("paperItem", paperItemId)
                .param("seq", clientSeq).param("payload", payloadJson).param("answered", answered)
                .param("now", utc(now))
                .update() == 1;
    }

    private static final String LATE_SELECT = """
            SELECT l.id, l.attempt_id, a.user_id, l.item_key, l.client_seq, l.payload::text AS payload, l.received_at,
                   l.decision, l.decided_by, l.decided_at
              FROM delivery.late_answer_submissions l JOIN delivery.exam_attempts a ON a.id = l.attempt_id
            """;

    private static LateAnswer late(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new LateAnswer(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class),
                rs.getObject("user_id", UUID.class), rs.getString("item_key"), rs.getLong("client_seq"),
                rs.getString("payload"), rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                rs.getString("decision"), rs.getObject("decided_by", UUID.class),
                instant(rs.getObject("decided_at", OffsetDateTime.class)));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
