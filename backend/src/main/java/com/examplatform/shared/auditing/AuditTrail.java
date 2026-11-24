package com.examplatform.shared.auditing;

import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records audit events through the outbox in the caller's transaction, so an audited state change and its
 * audit entry commit or roll back together (PRD AUD-1/AUD-3, invariant 7).
 */
@Component
public class AuditTrail {

    private final OutboxWriter outbox;
    private final UuidV7 ids;
    private final Clock clock;

    public AuditTrail(OutboxWriter outbox, UuidV7 ids, Clock clock) {
        this.outbox = outbox;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event) {
        UUID aggregateId = event.targetId() != null ? event.targetId()
                : event.actorId() != null ? event.actorId() : ids.next();
        var envelope = new EventEnvelope<>(ids.next(), AuditEvent.TYPE, 1, clock.instant(), aggregateId, null, event);
        outbox.append(Topics.AUDIT_TRAIL, aggregateId.toString(), event.targetType(), envelope);
    }
}
