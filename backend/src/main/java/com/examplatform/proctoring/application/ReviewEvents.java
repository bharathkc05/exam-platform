package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.events.proctoring.ReviewCaseEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Review case events and proctoring audit entries, written to the outbox in the caller's transaction (invariant 7). */
@Component
class ReviewEvents {

    static final String CASE = "ReviewCase";
    static final String FLAG = "RiskFlag";

    static final String CASE_CLAIMED = "REVIEW_CASE_CLAIMED";
    static final String CASE_RELEASED = "REVIEW_CASE_RELEASED";
    static final String CASE_RESOLVED = "REVIEW_CASE_RESOLVED";
    static final String CASE_ESCALATED = "REVIEW_CASE_ESCALATED";
    static final String CASE_REOPENED = "REVIEW_CASE_REOPENED";
    static final String CASE_OPENED_MANUALLY = "REVIEW_CASE_OPENED";
    static final String NOTE_ADDED = "REVIEW_NOTE_ADDED";
    static final String FLAG_DISMISSED = "FLAG_DISMISSED";

    private final OutboxWriter outbox;
    private final AuditTrail audit;
    private final UuidV7 ids;

    ReviewEvents(OutboxWriter outbox, AuditTrail audit, UuidV7 ids) {
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
    }

    /** {@code proctoring.review.lifecycle}, keyed by attemptId (ARCHITECTURE §5.4). */
    void publishPending(ReviewCase reviewCase) {
        for (ReviewCaseEvent event : reviewCase.drainEvents()) {
            outbox.append(Topics.REVIEW_LIFECYCLE, reviewCase.attemptId().toString(), CASE,
                    new EventEnvelope<>(ids.next(), ReviewCaseEvent.TYPE, 1, event.at(), reviewCase.attemptId(), null,
                            event));
        }
    }

    void audit(CurrentUser actor, String action, ReviewCase reviewCase, RequestOrigin origin, String reason,
               Map<String, Object> details) {
        audit.record(new AuditEvent(actor.userId(), actor.role().name(), action, CASE, reviewCase.id(),
                reviewCase.examId(), reviewCase.attemptId(), origin.ip(), reason, details));
    }

    void auditFlag(CurrentUser actor, String action, UUID flagId, UUID examId, UUID attemptId, RequestOrigin origin,
                   String reason, Map<String, Object> details) {
        audit.record(new AuditEvent(actor.userId(), actor.role().name(), action, FLAG, flagId, examId, attemptId,
                origin.ip(), reason, details));
    }

    void auditSystem(String action, ReviewCase reviewCase, String reason) {
        audit.record(new AuditEvent(null, "SYSTEM", action, CASE, reviewCase.id(), reviewCase.examId(),
                reviewCase.attemptId(), null, reason, Map.of()));
    }
}
