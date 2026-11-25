package com.examplatform.delivery.persistence;

import com.examplatform.shared.attempts.RunningAttempts;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** PRD AUTH-7: delivery's answer to "does this user have a running attempt?". */
@Repository
class RunningAttemptsDao implements RunningAttempts {

    private final JdbcClient jdbc;

    RunningAttemptsDao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<RunningAttempt> forUser(UUID userId) {
        return jdbc.sql("""
                        SELECT id, exam_id FROM delivery.exam_attempts
                         WHERE user_id = :user AND status IN ('IN_PROGRESS', 'PAUSED_BY_PROCTOR')
                        """)
                .param("user", userId)
                .query((rs, n) -> new RunningAttempt(rs.getObject("id", UUID.class), rs.getObject("exam_id", UUID.class)))
                .list();
    }
}
