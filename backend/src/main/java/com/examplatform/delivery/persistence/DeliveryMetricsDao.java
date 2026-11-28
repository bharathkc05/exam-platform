package com.examplatform.delivery.persistence;

import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Cheap counts behind the exam-day gauges (PRD NFR-11, ARCHITECTURE §7.4). Each uses a partial or exam index. */
@Repository
public class DeliveryMetricsDao {

    private final JdbcClient jdbc;

    public DeliveryMetricsDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Running attempts by state: IN_PROGRESS and PAUSED_BY_PROCTOR. */
    public Map<String, Long> liveAttemptsByState() {
        return jdbc.sql("""
                        SELECT 'IN_PROGRESS' AS state, count(*) AS n FROM delivery.exam_attempts WHERE status = 'IN_PROGRESS'
                        UNION ALL
                        SELECT 'PAUSED_BY_PROCTOR', count(*) FROM delivery.exam_attempts WHERE status = 'PAUSED_BY_PROCTOR'
                        """)
                .query((rs, n) -> Map.entry(rs.getString("state"), rs.getLong("n")))
                .list().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** Snapshot job progress over exams whose job is running or has failures (PRD SNP-3). */
    public SnapshotProgress snapshotProgress() {
        return jdbc.sql("""
                        SELECT count(a.id)                                                         AS attempts,
                               count(s.attempt_id)                                                 AS generated,
                               count(f.attempt_id)                                                 AS failed
                          FROM delivery.exams e
                          JOIN delivery.exam_attempts a ON a.exam_id = e.id
                          LEFT JOIN delivery.paper_snapshots s ON s.attempt_id = a.id
                          LEFT JOIN delivery.snapshot_failures f ON f.attempt_id = a.id
                         WHERE e.snapshot_job_status IN ('RUNNING', 'PARTIAL_FAILURE')
                           AND e.status IN ('SCHEDULED', 'OPEN')
                        """)
                .query((rs, n) -> new SnapshotProgress(rs.getLong("attempts"), rs.getLong("generated"),
                        rs.getLong("failed")))
                .single();
    }

    public record SnapshotProgress(long attempts, long generated, long failed) {
        public long pending() {
            return Math.max(0, attempts - generated - failed);
        }
    }
}
