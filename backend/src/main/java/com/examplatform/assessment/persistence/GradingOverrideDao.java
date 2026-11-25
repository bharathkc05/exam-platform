package com.examplatform.assessment.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Exam-scoped grading overrides (PRD GRD-6). At most one active override per (exam, paper item, question). */
@Repository
public class GradingOverrideDao {

    public record Active(UUID id, UUID paperItemId, UUID questionId, String payloadJson, String ruleJson) {
    }

    private final JdbcClient jdbc;

    public GradingOverrideDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Active> active(UUID examId) {
        return jdbc.sql("""
                        SELECT id, paper_item_id, question_id, payload_override::text AS payload, rule_override::text AS rule
                          FROM assessment.grading_overrides
                         WHERE exam_id = :exam AND superseded_at IS NULL
                        """)
                .param("exam", examId)
                .query((rs, n) -> new Active(rs.getObject("id", UUID.class), rs.getObject("paper_item_id", UUID.class),
                        rs.getObject("question_id", UUID.class), rs.getString("payload"), rs.getString("rule")))
                .list();
    }

    /** Supersedes the active override for the target (if any) and inserts the new one. */
    public void replace(UUID id, UUID examId, UUID paperItemId, UUID questionId, String payloadJson, String ruleJson,
                        String reason, UUID actorId, Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        jdbc.sql("""
                        UPDATE assessment.grading_overrides SET superseded_at = :now
                         WHERE exam_id = :exam AND paper_item_id = :item AND question_id = :question
                           AND superseded_at IS NULL
                        """)
                .param("now", at).param("exam", examId).param("item", paperItemId).param("question", questionId)
                .update();
        jdbc.sql("""
                        INSERT INTO assessment.grading_overrides
                          (id, exam_id, paper_item_id, question_id, payload_override, rule_override, reason, created_by,
                           created_at)
                        VALUES (:id, :exam, :item, :question, CAST(:payload AS jsonb), CAST(:rule AS jsonb), :reason,
                                :actor, :now)
                        """)
                .param("id", id).param("exam", examId).param("item", paperItemId).param("question", questionId)
                .param("payload", payloadJson).param("rule", ruleJson).param("reason", reason)
                .param("actor", actorId).param("now", at)
                .update();
    }
}
