package com.examplatform.delivery.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Exam membership tables: owners, cohorts, candidates (with accommodations) and proctor assignments
 * (PRD EXM-1, ACC-1; ARCHITECTURE §5.2).
 */
@Repository
public class ExamRosterDao {

    public record CandidateRow(UUID userId, String source, int extraSeconds, boolean accessibilityMode, String notes,
                               UUID attemptId, String attemptStatus) {
    }

    public record ProctorAssignment(UUID proctorId, UUID candidateId) {
    }

    private final JdbcClient jdbc;

    public ExamRosterDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- owners ------------------------------------------------------------------------------------------

    public void addOwner(UUID examId, UUID userId) {
        jdbc.sql("INSERT INTO delivery.exam_owners (exam_id, user_id) VALUES (:exam, :user) ON CONFLICT DO NOTHING")
                .param("exam", examId).param("user", userId).update();
    }

    public void replaceCoOwners(UUID examId, UUID creatorId, Collection<UUID> coOwners) {
        jdbc.sql("DELETE FROM delivery.exam_owners WHERE exam_id = :exam AND user_id <> :creator")
                .param("exam", examId).param("creator", creatorId).update();
        coOwners.forEach(owner -> addOwner(examId, owner));
    }

    public boolean isOwner(UUID examId, UUID userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery.exam_owners WHERE exam_id = :exam AND user_id = :user)")
                .param("exam", examId).param("user", userId).query(Boolean.class).single();
    }

    public List<UUID> owners(UUID examId) {
        return jdbc.sql("SELECT user_id FROM delivery.exam_owners WHERE exam_id = :exam ORDER BY user_id")
                .param("exam", examId).query(UUID.class).list();
    }

    public List<UUID> examsOwnedBy(UUID userId) {
        return jdbc.sql("SELECT exam_id FROM delivery.exam_owners WHERE user_id = :user")
                .param("user", userId).query(UUID.class).list();
    }

    // ---- cohorts and individual candidates (configured while DRAFT) ---------------------------------------

    public void replaceCohorts(UUID examId, Collection<UUID> cohortIds) {
        jdbc.sql("DELETE FROM delivery.exam_cohorts WHERE exam_id = :exam").param("exam", examId).update();
        for (UUID cohortId : cohortIds) {
            jdbc.sql("INSERT INTO delivery.exam_cohorts (exam_id, cohort_id) VALUES (:exam, :cohort)")
                    .param("exam", examId).param("cohort", cohortId).update();
        }
    }

    public Set<UUID> cohorts(UUID examId) {
        return jdbc.sql("SELECT cohort_id FROM delivery.exam_cohorts WHERE exam_id = :exam")
                .param("exam", examId).query(UUID.class).set();
    }

    public void replaceIndividuals(UUID examId, Collection<UUID> userIds) {
        jdbc.sql("DELETE FROM delivery.exam_candidates WHERE exam_id = :exam AND source = 'INDIVIDUAL'")
                .param("exam", examId).update();
        for (UUID userId : userIds) {
            jdbc.sql("""
                            INSERT INTO delivery.exam_candidates (exam_id, user_id, source)
                            VALUES (:exam, :user, 'INDIVIDUAL') ON CONFLICT DO NOTHING
                            """)
                    .param("exam", examId).param("user", userId).update();
        }
    }

    public Set<UUID> individuals(UUID examId) {
        return jdbc.sql("SELECT user_id FROM delivery.exam_candidates WHERE exam_id = :exam AND source = 'INDIVIDUAL'")
                .param("exam", examId).query(UUID.class).set();
    }

    // ---- materialized candidates --------------------------------------------------------------------------

    /** Adds a cohort-sourced candidate unless already present; returns whether it was added. */
    public boolean addCohortCandidate(UUID examId, UUID userId, int extraSeconds, boolean accessibilityMode,
                                      Instant now) {
        return jdbc.sql("""
                        INSERT INTO delivery.exam_candidates
                          (exam_id, user_id, source, extra_time_seconds, accessibility_mode, updated_at)
                        VALUES (:exam, :user, 'COHORT', :extra, :a11y, :now) ON CONFLICT DO NOTHING
                        """)
                .param("exam", examId).param("user", userId).param("extra", extraSeconds)
                .param("a11y", accessibilityMode).param("now", utc(now)).update() == 1;
    }

    public void setAccommodation(UUID examId, UUID userId, int extraSeconds, boolean accessibilityMode, String notes,
                                 Instant now) {
        jdbc.sql("""
                        UPDATE delivery.exam_candidates
                           SET extra_time_seconds = :extra, accessibility_mode = :a11y, notes = :notes, updated_at = :now
                         WHERE exam_id = :exam AND user_id = :user
                        """)
                .param("exam", examId).param("user", userId).param("extra", extraSeconds)
                .param("a11y", accessibilityMode).param("notes", notes).param("now", utc(now)).update();
    }

    /** On unpublish: cohort-derived rows are dropped (they are re-derived at the next publish). */
    public void removeCohortCandidates(UUID examId) {
        jdbc.sql("DELETE FROM delivery.exam_candidates WHERE exam_id = :exam AND source = 'COHORT'")
                .param("exam", examId).update();
    }

    public Set<UUID> candidateIds(UUID examId) {
        return jdbc.sql("SELECT user_id FROM delivery.exam_candidates WHERE exam_id = :exam")
                .param("exam", examId).query(UUID.class).set();
    }

    public List<CandidateRow> candidates(UUID examId) {
        return jdbc.sql("""
                        SELECT c.user_id, c.source, c.extra_time_seconds, c.accessibility_mode, c.notes,
                               a.id AS attempt_id, a.status AS attempt_status
                          FROM delivery.exam_candidates c
                          LEFT JOIN delivery.exam_attempts a ON a.exam_id = c.exam_id AND a.user_id = c.user_id
                         WHERE c.exam_id = :exam
                         ORDER BY c.user_id
                        """)
                .param("exam", examId)
                .query((rs, n) -> new CandidateRow(rs.getObject("user_id", UUID.class), rs.getString("source"),
                        rs.getInt("extra_time_seconds"), rs.getBoolean("accessibility_mode"), rs.getString("notes"),
                        rs.getObject("attempt_id", UUID.class), rs.getString("attempt_status")))
                .list();
    }

    public Optional<CandidateRow> candidate(UUID examId, UUID userId) {
        return candidates(examId).stream().filter(c -> c.userId().equals(userId)).findFirst();
    }

    /** Largest accommodation extra time of the exam, which extends its effective hard close (PRD ACC-2, RES-5). */
    public int maxExtraSeconds(UUID examId) {
        return jdbc.sql("SELECT coalesce(max(extra_time_seconds), 0) FROM delivery.exam_candidates WHERE exam_id = :exam")
                .param("exam", examId).query(Integer.class).single();
    }

    // ---- proctors ----------------------------------------------------------------------------------------

    public void replaceProctorAssignments(UUID examId, Collection<ProctorAssignment> assignments) {
        jdbc.sql("DELETE FROM delivery.proctor_assignments WHERE exam_id = :exam").param("exam", examId).update();
        for (ProctorAssignment assignment : assignments) {
            jdbc.sql("""
                            INSERT INTO delivery.proctor_assignments (exam_id, proctor_id, candidate_id)
                            VALUES (:exam, :proctor, :candidate) ON CONFLICT DO NOTHING
                            """)
                    .param("exam", examId).param("proctor", assignment.proctorId())
                    .param("candidate", assignment.candidateId()).update();
        }
    }

    public List<ProctorAssignment> proctorAssignments(UUID examId) {
        return jdbc.sql("""
                        SELECT proctor_id, candidate_id FROM delivery.proctor_assignments
                         WHERE exam_id = :exam ORDER BY proctor_id, candidate_id NULLS FIRST
                        """)
                .param("exam", examId)
                .query((rs, n) -> new ProctorAssignment(rs.getObject("proctor_id", UUID.class),
                        rs.getObject("candidate_id", UUID.class)))
                .list();
    }

    /** Whether the proctor is assigned to the whole exam or to this candidate (PRD §2, ARCHITECTURE §6.2). */
    public boolean isAssignedProctor(UUID examId, UUID proctorId, UUID candidateId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM delivery.proctor_assignments
                                        WHERE exam_id = :exam AND proctor_id = :proctor
                                          AND (candidate_id IS NULL OR candidate_id = :candidate))
                        """)
                .param("exam", examId).param("proctor", proctorId).param("candidate", candidateId)
                .query(Boolean.class).single();
    }

    /** Exams the proctor is assigned to, whole or for some candidates. */
    public List<UUID> examsAssignedTo(UUID proctorId) {
        return jdbc.sql("SELECT DISTINCT exam_id FROM delivery.proctor_assignments WHERE proctor_id = :proctor")
                .param("proctor", proctorId).query(UUID.class).list();
    }

    /** Whether the proctor has any assignment in the exam. */
    public boolean hasAnyAssignment(UUID examId, UUID proctorId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery.proctor_assignments WHERE exam_id = :exam AND proctor_id = :proctor)")
                .param("exam", examId).param("proctor", proctorId).query(Boolean.class).single();
    }

    /** Live-proctored exams in SCHEDULED or OPEN; {@code proctorId == null} lists all of them (PRD LIV-2). */
    public List<LiveExamRow> liveExams(UUID proctorId, UUID examId) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.id, e.title, e.status, e.entry_opens_at,
                       e.hard_close_at + make_interval(secs => coalesce(
                           (SELECT max(c.extra_time_seconds) FROM delivery.exam_candidates c WHERE c.exam_id = e.id), 0))
                           AS effective_close_at
                  FROM delivery.exams e
                 WHERE 'LIVE_PROCTORING' = ANY (e.capabilities) AND e.status IN ('SCHEDULED', 'OPEN')
                """);
        if (proctorId != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM delivery.proctor_assignments p WHERE p.exam_id = e.id AND p.proctor_id = :proctor)");
        }
        if (examId != null) {
            sql.append(" AND e.id = :exam");
        }
        sql.append(" ORDER BY e.entry_opens_at, e.id");
        var statement = jdbc.sql(sql.toString());
        if (proctorId != null) {
            statement = statement.param("proctor", proctorId);
        }
        if (examId != null) {
            statement = statement.param("exam", examId);
        }
        return statement.query((rs, n) -> new LiveExamRow(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getString("status"), rs.getObject("entry_opens_at", OffsetDateTime.class).toInstant(),
                rs.getObject("effective_close_at", OffsetDateTime.class).toInstant())).list();
    }

    public record LiveExamRow(UUID id, String title, String status, Instant entryOpensAt, Instant effectiveCloseAt) {
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
