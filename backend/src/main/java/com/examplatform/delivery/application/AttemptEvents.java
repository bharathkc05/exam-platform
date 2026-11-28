package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes attempt lifecycle events, audit entries and server-sourced flags to the outbox in the caller's
 * transaction (invariant 7, PRD AUD-1/AUD-3). Rejected transitions are audited in their own transaction, because
 * the command's transaction rolls back (PRD §7.1).
 */
@Component
class AttemptEvents {

    static final String ATTEMPT = "ExamAttempt";

    static final String SYSTEM_CHECK_PASSED = "SYSTEM_CHECK_PASSED";
    static final String CONSENT_RECORDED = "CONSENT_RECORDED";
    static final String HONESTY_DECLARED = "HONESTY_DECLARED";
    static final String ATTEMPT_STARTED = "ATTEMPT_STARTED";
    static final String ATTEMPT_RESUMED_SESSION = "ATTEMPT_SESSION_TAKEOVER";
    static final String SECTION_ADVANCED = "SECTION_ADVANCED";
    static final String ATTEMPT_SUBMITTED = "ATTEMPT_SUBMITTED";
    static final String ATTEMPT_AUTO_SUBMITTED = "ATTEMPT_AUTO_SUBMITTED";
    static final String ATTEMPT_PAUSED = "ATTEMPT_PAUSED";
    static final String ATTEMPT_RESUMED = "ATTEMPT_RESUMED";
    static final String ATTEMPT_AUTO_RESUMED = "ATTEMPT_AUTO_RESUMED";
    static final String ATTEMPT_EXTENDED = "ATTEMPT_EXTENDED";
    static final String ATTEMPT_TERMINATED = "ATTEMPT_TERMINATED";
    static final String ATTEMPT_DEADLINE_RECOMPUTED = "ATTEMPT_DEADLINE_RECOMPUTED";
    static final String LOCK_FORCE_RELEASED = "SESSION_LOCK_FORCE_RELEASED";
    static final String TRANSITION_REJECTED = "ATTEMPT_TRANSITION_REJECTED";
    static final String ANSWER_REJECTED = "ANSWER_REJECTED";

    static final String FLAG_DEVICE_CHANGE = "DEVICE_CHANGE";
    static final String FLAG_LATE_SYNC_REJECTED = "LATE_SYNC_REJECTED";

    private static final Logger log = LoggerFactory.getLogger(AttemptEvents.class);

    private final OutboxWriter outbox;
    private final AuditTrail audit;
    private final UuidV7 ids;
    private final Clock clock;
    private final TransactionTemplate separateTx;

    AttemptEvents(OutboxWriter outbox, AuditTrail audit, UuidV7 ids, Clock clock,
                  PlatformTransactionManager transactionManager) {
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.separateTx = new TransactionTemplate(transactionManager);
        this.separateTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Drains the aggregate's lifecycle events to {@code exam.attempt.lifecycle}, keyed by attemptId (§5.4). */
    void publishPending(ExamAttempt attempt) {
        for (AttemptLifecycleEvent event : attempt.drainEvents()) {
            outbox.append(Topics.ATTEMPT_LIFECYCLE, attempt.id().toString(), ATTEMPT,
                    new EventEnvelope<>(ids.next(), AttemptLifecycleEvent.TYPE, 1, event.at(), attempt.id(), null,
                            event));
        }
    }

    /** A server-observed flag for proctoring (PRD FLG-1/FLG-2); keyed by attemptId. */
    void flag(ExamAttempt attempt, String code, Map<String, String> details) {
        flag(attempt.id(), attempt.examId(), attempt.userId(), code, details);
    }

    void flag(UUID attemptId, UUID examId, UUID userId, String code, Map<String, String> details) {
        FlagRaised flag = FlagRaised.server(attemptId, examId, userId, code, clock.instant(), details);
        outbox.append(Topics.TELEMETRY_FLAGGED, attemptId.toString(), ATTEMPT,
                new EventEnvelope<>(ids.next(), FlagRaised.TYPE, 1, flag.serverTime(), attemptId, null, flag));
    }

    void audit(CurrentUser actor, String action, ExamAttempt attempt, RequestOrigin origin, String reason,
               Map<String, Object> details) {
        audit.record(new AuditEvent(actor.userId(), actor.role().name(), action, ATTEMPT, attempt.id(),
                attempt.examId(), attempt.id(), origin.ip(), reason, details));
    }

    void auditSystem(String action, ExamAttempt attempt, String reason, Map<String, Object> details) {
        audit.record(new AuditEvent(null, "SYSTEM", action, ATTEMPT, attempt.id(), attempt.examId(), attempt.id(),
                null, reason, details));
    }

    /** PRD §7.1: a rejected transition is audited even though the command rolls back. Never fails the caller. */
    void auditRejected(CurrentUser actor, UUID attemptId, UUID examId, AttemptState from, String command,
                       RequestOrigin origin) {
        try {
            separateTx.executeWithoutResult(s -> {
                Map<String, Object> details = new HashMap<>();
                details.put("from", from.name());
                details.put("command", command);
                audit.record(new AuditEvent(actor == null ? null : actor.userId(),
                        actor == null ? "SYSTEM" : actor.role().name(), TRANSITION_REJECTED, ATTEMPT, attemptId,
                        examId, attemptId, origin.ip(), null, details));
            });
        } catch (RuntimeException e) {
            log.warn("Could not audit rejected {} on attempt {}", command, attemptId, e);
        }
    }

    /** PRD F20: forged answers for items outside the snapshot are rejected and audited. */
    void auditForgedAnswer(CurrentUser actor, UUID attemptId, UUID examId, RequestOrigin origin) {
        try {
            separateTx.executeWithoutResult(s -> audit.record(new AuditEvent(actor.userId(), actor.role().name(),
                    ANSWER_REJECTED, ATTEMPT, attemptId, examId, attemptId, origin.ip(), "ITEM_NOT_IN_SNAPSHOT",
                    Map.of())));
        } catch (RuntimeException e) {
            log.warn("Could not audit rejected answer on attempt {}", attemptId, e);
        }
    }
}
