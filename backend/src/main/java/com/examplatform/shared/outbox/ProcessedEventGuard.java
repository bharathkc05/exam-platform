package com.examplatform.shared.outbox;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Consumer-side idempotency (CLAUDE.md invariant 8, AD-12). Call it first, inside the same transaction as the
 * consumer's effect: if the effect rolls back, the marker rolls back with it and the redelivery is processed.
 */
@Component
public class ProcessedEventGuard {

    private final JdbcClient jdbc;

    public ProcessedEventGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return {@code true} exactly once per (consumerGroup, eventId); {@code false} for duplicates */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(String consumerGroup, UUID eventId) {
        int inserted = jdbc.sql("""
                        INSERT INTO infra.processed_events (consumer_group, event_id)
                        VALUES (:group, :eventId)
                        ON CONFLICT DO NOTHING
                        """)
                .param("group", consumerGroup)
                .param("eventId", eventId)
                .update();
        return inserted == 1;
    }
}
