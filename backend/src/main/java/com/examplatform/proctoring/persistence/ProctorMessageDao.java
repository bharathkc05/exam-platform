package com.examplatform.proctoring.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Warnings, messages and raised hands between proctors and candidates (PRD LIV-3, LIV-5). */
@Repository
public class ProctorMessageDao {

    public record MessageRow(UUID id, UUID attemptId, UUID examId, UUID authorId, String direction, String kind,
                             String body, Instant ackedAt, Instant createdAt) {
    }

    private static final String COLUMNS =
            "id, attempt_id, exam_id, author_id, direction, kind, body, acked_at, created_at";

    private final JdbcClient jdbc;

    public ProctorMessageDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false when the attempt already has an open raised hand (unique partial index) */
    public boolean insert(MessageRow m) {
        return jdbc.sql("""
                        INSERT INTO proctoring.proctor_messages
                               (id, attempt_id, exam_id, author_id, direction, kind, body, created_at)
                        VALUES (:id, :attempt, :exam, :author, :direction, :kind, :body, :at)
                        ON CONFLICT DO NOTHING
                        """)
                .param("id", m.id()).param("attempt", m.attemptId()).param("exam", m.examId())
                .param("author", m.authorId()).param("direction", m.direction()).param("kind", m.kind())
                .param("body", m.body()).param("at", utc(m.createdAt()))
                .update() == 1;
    }

    public Optional<MessageRow> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM proctoring.proctor_messages WHERE id = :id")
                .param("id", id).query(ProctorMessageDao::row).optional();
    }

    /** @return true when this call acknowledged it (it was open) */
    public boolean ack(UUID id, Instant at) {
        return jdbc.sql("UPDATE proctoring.proctor_messages SET acked_at = :at WHERE id = :id AND acked_at IS NULL")
                .param("id", id).param("at", utc(at)).update() == 1;
    }

    /** Closes the attempt's open raised hand, if any (a proctor replied or dismissed it). */
    public Optional<UUID> ackOpenHand(UUID attemptId, Instant at) {
        return jdbc.sql("""
                        UPDATE proctoring.proctor_messages SET acked_at = :at
                         WHERE attempt_id = :attempt AND kind = 'RAISE_HAND' AND acked_at IS NULL
                        RETURNING id
                        """)
                .param("attempt", attemptId).param("at", utc(at)).query(UUID.class).optional();
    }

    public List<MessageRow> openHands(UUID examId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM proctoring.proctor_messages
                        WHERE exam_id = :exam AND kind = 'RAISE_HAND' AND acked_at IS NULL
                        ORDER BY created_at
                        """)
                .param("exam", examId).query(ProctorMessageDao::row).list();
    }

    /** Proctor-to-candidate warnings and messages the candidate has not acknowledged yet. */
    public List<MessageRow> unacknowledgedForCandidate(UUID attemptId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM proctoring.proctor_messages
                        WHERE attempt_id = :attempt AND direction = 'PROCTOR_TO_CANDIDATE' AND acked_at IS NULL
                        ORDER BY created_at
                        """)
                .param("attempt", attemptId).query(ProctorMessageDao::row).list();
    }

    public List<MessageRow> forAttempt(UUID attemptId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM proctoring.proctor_messages WHERE attempt_id = :attempt ORDER BY created_at")
                .param("attempt", attemptId).query(ProctorMessageDao::row).list();
    }

    private static MessageRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        OffsetDateTime acked = rs.getObject("acked_at", OffsetDateTime.class);
        return new MessageRow(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class),
                rs.getObject("exam_id", UUID.class), rs.getObject("author_id", UUID.class), rs.getString("direction"),
                rs.getString("kind"), rs.getString("body"), acked == null ? null : acked.toInstant(),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
