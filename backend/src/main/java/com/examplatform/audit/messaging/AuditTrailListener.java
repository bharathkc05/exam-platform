package com.examplatform.audit.messaging;

import com.examplatform.audit.application.AuditWriter;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.audit.AuditEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** {@code audit-writer} (AD-11): one consumer on the single-partition topic, so the chain has a total order. */
@Component
class AuditTrailListener {

    private final AuditWriter writer;

    AuditTrailListener(AuditWriter writer) {
        this.writer = writer;
    }

    @KafkaListener(topics = Topics.AUDIT_TRAIL, groupId = "audit-writer", concurrency = "1")
    void on(EventEnvelope<AuditEvent> event) {
        writer.append(event);
    }
}
