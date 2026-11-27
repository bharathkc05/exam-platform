package com.examplatform.audit.application;

import com.examplatform.audit.domain.CanonicalJson;
import com.examplatform.audit.domain.HashChain;
import com.examplatform.audit.persistence.AuditDao;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only writer of {@code audit.audit_logs} (invariant 10, PRD AUD-2, AD-11): one consumer on the single-partition
 * topic appends each event once (deduped by eventId), extending the hash chain under the locked head row.
 */
@Service
public class AuditWriter {

    static final String GROUP = "audit-writer";

    private final AuditDao dao;
    private final ProcessedEventGuard guard;
    private final Clock clock;

    AuditWriter(AuditDao dao, ProcessedEventGuard guard, Clock clock) {
        this.dao = dao;
        this.guard = guard;
        this.clock = clock;
    }

    /** @return whether the event was appended (false for a redelivery) */
    @Transactional
    public boolean append(EventEnvelope<AuditEvent> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId())) {
            return false;
        }
        AuditEvent e = envelope.payload();
        AuditDao.Head head = dao.lockHead();
        long seq = head.lastSeq() + 1;
        String details = CanonicalJson.of(e.details());
        Instant occurredAt = envelope.occurredAt().truncatedTo(ChronoUnit.MILLIS);
        String ip = blankToNull(e.ip());
        HashChain.Entry entry = new HashChain.Entry(seq, envelope.eventId(), occurredAt, e.actorId(), e.actorRole(),
                e.action(), e.targetType(), e.targetId(), e.examId(), e.attemptId(), ip, e.reason(), details);
        byte[] hash = HashChain.next(head.lastHash(), entry);
        dao.insert(new AuditDao.Row(seq, envelope.eventId(), occurredAt, clock.instant(), e.actorId(), e.actorRole(),
                e.action(), e.targetType(), e.targetId(), e.examId(), e.attemptId(), ip, e.reason(), details,
                head.lastHash(), hash));
        dao.advanceHead(seq, hash);
        return true;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
