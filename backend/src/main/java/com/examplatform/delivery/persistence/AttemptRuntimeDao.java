package com.examplatform.delivery.persistence;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Attempt runtime rows written without JPA (AD-16): answers and their revisions, late answers, system checks,
 * consents, time adjustments, and the degraded session lock (PRD F8). Never changes attempt status (invariant 4).
 */
@Repository
public class AttemptRuntimeDao {

    /** What a failed save is diagnosed against (PRD SAV-4/SAV-5). */
    public record AttemptGate(UUID examId, UUID userId, String status, String activeSessionId, Instant deadlineAt,
                              Instant submittedAt, int currentSection, Instant sectionDeadlineAt) {
    }

    public record AckedAnswer(String itemKey, long clientSeq, String payload, boolean answered) {
    }

    /** Outcome of the degraded session compare-and-set (PRD F8). */
    public record SessionCas(boolean acquired, String previousHolder) {
    }

    public record ConsentRow(String version, String decision, Instant at) {
    }

    private final JdbcClient jdbc;

    public AttemptRuntimeDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- answers (PRD SAV-1, SAV-4, SAV-5) ----------------------------------------------------------------

    /**
     * One statement (ARCHITECTURE §4.2): stores the answer only if the attempt accepts saves from this session for
     * this section, and only if {@code clientSeq} beats the stored one. Saves are accepted while IN_PROGRESS, and for
     * an attempt auto-submitted at its deadline, until {@code deadline + grace}; a running section accepts them until
     * {@code sectionDeadline + grace}.
     *
     * @return the stored sequence if this save won, empty otherwise
     */
    public OptionalLong upsertAnswer(UUID attemptId, String sessionId, int sectionOrdinal, String itemKey,
                                     UUID paperItemId, long clientSeq, String payloadJson, boolean answered,
                                     Instant now, Duration grace) {
        return jdbc.sql("""
                        WITH gate AS (
                          SELECT a.id FROM delivery.exam_attempts a
                           WHERE a.id = :attempt AND a.active_session_id = :sid
                             AND a.current_section = :section
                             AND :now <= a.deadline_at + make_interval(secs => :grace)
                             AND ( (a.status = 'IN_PROGRESS'
                                    AND (a.section_deadline_at IS NULL OR :now <= a.section_deadline_at + make_interval(secs => :grace)))
                                OR (a.status = 'AUTO_SUBMITTED' AND a.submitted_at >= a.deadline_at) )
                        )
                        INSERT INTO delivery.answers (attempt_id, item_key, paper_item_id, client_seq, payload, answered, updated_at)
                        SELECT :attempt, :item, :paperItem, :seq, CAST(:payload AS jsonb), :answered, :now FROM gate
                        ON CONFLICT (attempt_id, item_key) DO UPDATE
                           SET client_seq = EXCLUDED.client_seq, payload = EXCLUDED.payload,
                               answered = EXCLUDED.answered, updated_at = EXCLUDED.updated_at
                         WHERE answers.client_seq < EXCLUDED.client_seq
                        RETURNING client_seq
                        """)
                .param("attempt", attemptId).param("sid", sessionId).param("section", sectionOrdinal)
                .param("now", utc(now)).param("grace", grace.toSeconds())
                .param("item", itemKey).param("paperItem", paperItemId).param("seq", clientSeq)
                .param("payload", payloadJson).param("answered", answered)
                .query(Long.class).optional()
                .map(OptionalLong::of).orElse(OptionalLong.empty());
    }

    public void insertRevision(UUID attemptId, String itemKey, long clientSeq, String payloadJson, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.answer_revisions (attempt_id, item_key, client_seq, payload, received_at)
                        VALUES (:attempt, :item, :seq, CAST(:payload AS jsonb), :now)
                        """)
                .param("attempt", attemptId).param("item", itemKey).param("seq", clientSeq)
                .param("payload", payloadJson).param("now", utc(now)).update();
    }

    public OptionalLong storedSeq(UUID attemptId, String itemKey) {
        return jdbc.sql("SELECT client_seq FROM delivery.answers WHERE attempt_id = :attempt AND item_key = :item")
                .param("attempt", attemptId).param("item", itemKey)
                .query(Long.class).optional()
                .map(OptionalLong::of).orElse(OptionalLong.empty());
    }

    public Optional<AttemptGate> gate(UUID attemptId) {
        return jdbc.sql("""
                        SELECT exam_id, user_id, status, active_session_id, deadline_at, submitted_at, current_section,
                               section_deadline_at
                          FROM delivery.exam_attempts WHERE id = :attempt
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new AttemptGate(rs.getObject("exam_id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getString("status"),
                        rs.getString("active_session_id"), instant(rs.getObject("deadline_at", OffsetDateTime.class)),
                        instant(rs.getObject("submitted_at", OffsetDateTime.class)), rs.getInt("current_section"),
                        instant(rs.getObject("section_deadline_at", OffsetDateTime.class))))
                .optional();
    }

    /** PRD SAV-6: the acknowledged answers with their sequences, for rehydration. */
    public List<AckedAnswer> answers(UUID attemptId) {
        return jdbc.sql("""
                        SELECT item_key, client_seq, payload::text AS payload, answered
                          FROM delivery.answers WHERE attempt_id = :attempt ORDER BY item_key
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new AckedAnswer(rs.getString("item_key"), rs.getLong("client_seq"),
                        rs.getString("payload"), rs.getBoolean("answered")))
                .list();
    }

    /** PRD SAV-5: kept for the examiner's decision, never merged automatically. */
    public void insertLateAnswer(UUID id, UUID attemptId, String itemKey, long clientSeq, String payloadJson,
                                 Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.late_answer_submissions (id, attempt_id, item_key, client_seq, payload, received_at)
                        VALUES (:id, :attempt, :item, :seq, CAST(:payload AS jsonb), :now)
                        """)
                .param("id", id).param("attempt", attemptId).param("item", itemKey).param("seq", clientSeq)
                .param("payload", payloadJson).param("now", utc(now)).update();
    }

    // ---- system check and consent (PRD §5.6, SYS-1, PRV-1) -----------------------------------------------

    public void insertSystemCheck(UUID id, UUID attemptId, boolean passed, String resultsJson, String browser,
                                  String os, Integer bandwidthKbps, Integer rttMs, Integer clockOffsetMs,
                                  String baselineKey, String baselinePoseJson, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.system_checks (id, attempt_id, passed, results, browser, os, bandwidth_kbps,
                                                            rtt_ms, clock_offset_ms, baseline_object_key, baseline_pose,
                                                            created_at)
                        VALUES (:id, :attempt, :passed, CAST(:results AS jsonb), :browser, :os, :bandwidth, :rtt,
                                :offset, :baseline, CAST(:pose AS jsonb), :now)
                        """)
                .param("id", id).param("attempt", attemptId).param("passed", passed).param("results", resultsJson)
                .param("browser", browser).param("os", os).param("bandwidth", bandwidthKbps).param("rtt", rttMs)
                .param("offset", clockOffsetMs).param("baseline", baselineKey).param("pose", baselinePoseJson)
                .param("now", utc(now)).update();
    }

    public void insertConsent(UUID id, UUID attemptId, UUID userId, String version, String textSha256,
                              String decision, String ip, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.consents (id, attempt_id, user_id, consent_version, text_sha256, decision, ip,
                                                       created_at)
                        VALUES (:id, :attempt, :user, :version, :sha, :decision, CAST(:ip AS inet), :now)
                        """)
                .param("id", id).param("attempt", attemptId).param("user", userId).param("version", version)
                .param("sha", textSha256).param("decision", decision).param("ip", ip).param("now", utc(now))
                .update();
    }

    /** The candidate's latest consent decision for this attempt. */
    public Optional<ConsentRow> latestConsent(UUID attemptId) {
        return jdbc.sql("""
                        SELECT consent_version, decision, created_at FROM delivery.consents
                         WHERE attempt_id = :attempt ORDER BY created_at DESC, id DESC LIMIT 1
                        """)
                .param("attempt", attemptId)
                .query((rs, n) -> new ConsentRow(rs.getString("consent_version"), rs.getString("decision"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    // ---- time adjustments (PRD ATT-2, ACC-4) -------------------------------------------------------------

    public void insertTimeAdjustment(UUID id, UUID attemptId, String kind, long seconds, String reason,
                                     UUID actorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO delivery.attempt_time_adjustments (id, attempt_id, kind, seconds, reason, actor_id,
                                                                       created_at)
                        VALUES (:id, :attempt, :kind, :seconds, :reason, :actor, :now)
                        """)
                .param("id", id).param("attempt", attemptId).param("kind", kind)
                .param("seconds", Math.toIntExact(seconds)).param("reason", reason).param("actor", actorId)
                .param("now", utc(now)).update();
    }

    // ---- degraded session lock (PRD F8, ARCHITECTURE §7.3) -----------------------------------------------

    /**
     * Compare-and-set on {@code active_session_id}: succeeds when the attempt is unbound, already bound to this
     * session, or its holder has been silent since {@code staleBefore}. Running attempts only.
     *
     * @return whether {@code sessionId} now holds the attempt, and who held it before (may be {@code null})
     */
    public SessionCas casSession(UUID attemptId, String sessionId, Instant now, Instant staleBefore) {
        List<String> current = jdbc.sql("SELECT active_session_id FROM delivery.exam_attempts WHERE id = :attempt FOR UPDATE")
                .param("attempt", attemptId)
                .query((rs, n) -> rs.getString(1)).list();
        String previous = current.isEmpty() ? null : current.getFirst();
        int updated = jdbc.sql("""
                        UPDATE delivery.exam_attempts SET active_session_id = :sid, session_seen_at = :now
                         WHERE id = :attempt
                           AND (active_session_id IS NULL OR active_session_id = :sid
                                OR session_seen_at IS NULL OR session_seen_at < :stale)
                        """)
                .param("attempt", attemptId).param("sid", sessionId).param("now", utc(now))
                .param("stale", utc(staleBefore)).update();
        return new SessionCas(updated == 1, previous);
    }

    /** Degraded heartbeat: refreshes {@code session_seen_at} if the session still holds the attempt. */
    public boolean touchSession(UUID attemptId, String sessionId, Instant now) {
        return jdbc.sql("""
                        UPDATE delivery.exam_attempts SET session_seen_at = :now
                         WHERE id = :attempt AND active_session_id = :sid
                        """)
                .param("attempt", attemptId).param("sid", sessionId).param("now", utc(now)).update() == 1;
    }

    // ---- candidate accommodation (PRD ACC-1/2) -----------------------------------------------------------

    public record Accommodation(int extraSeconds, boolean accessibilityMode) {
    }

    public Optional<Accommodation> accommodation(UUID examId, UUID userId) {
        return jdbc.sql("""
                        SELECT extra_time_seconds, accessibility_mode FROM delivery.exam_candidates
                         WHERE exam_id = :exam AND user_id = :user
                        """)
                .param("exam", examId).param("user", userId)
                .query((rs, n) -> new Accommodation(rs.getInt(1), rs.getBoolean(2)))
                .optional();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
