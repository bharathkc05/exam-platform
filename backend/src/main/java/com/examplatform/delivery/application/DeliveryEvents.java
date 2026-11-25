package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.events.exam.ExamLifecycleEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Drains exam lifecycle events into the outbox and records delivery audit entries (PRD AUD-1, AUD-3). */
@Component
class DeliveryEvents {

    static final String EXAM_CREATED = "EXAM_CREATED";
    static final String EXAM_UPDATED = "EXAM_UPDATED";
    static final String EXAM_PUBLISHED = "EXAM_PUBLISHED";
    static final String EXAM_UNPUBLISHED = "EXAM_UNPUBLISHED";
    static final String EXAM_CANCELLED = "EXAM_CANCELLED";
    static final String EXAM_OWNERS_CHANGED = "EXAM_OWNERS_CHANGED";
    static final String PROCTORS_ASSIGNED = "PROCTORS_ASSIGNED";
    static final String ACCOMMODATION_CHANGED = "ACCOMMODATION_CHANGED";
    static final String SNAPSHOTS_GENERATED = "SNAPSHOTS_GENERATED";
    static final String SNAPSHOT_RETRY = "SNAPSHOT_RETRY";
    static final String RESULTS_RELEASED = "RESULTS_RELEASED";
    static final String EXAM_ARCHIVED = "EXAM_ARCHIVED";
    static final String REGRADE_REQUESTED = "REGRADE_REQUESTED";
    static final String LATE_ANSWER_DECIDED = "LATE_ANSWER_DECIDED";
    static final String RESULTS_EXPORTED = "RESULTS_EXPORTED";

    static final String EXAM = "Exam";

    private final OutboxWriter outbox;
    private final AuditTrail audit;
    private final UuidV7 ids;

    DeliveryEvents(OutboxWriter outbox, AuditTrail audit, UuidV7 ids) {
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
    }

    /** Writes the exam's pending lifecycle events to {@code exam.lifecycle}, keyed by examId (ARCHITECTURE §5.4). */
    void publishPending(Exam exam) {
        for (ExamLifecycleEvent event : exam.drainEvents()) {
            outbox.append(Topics.EXAM_LIFECYCLE, exam.id().toString(), EXAM,
                    new EventEnvelope<>(ids.next(), ExamLifecycleEvent.TYPE, 1, event.at(), exam.id(), null, event));
        }
    }

    void audit(CurrentUser actor, String action, Exam exam, RequestOrigin origin, Map<String, Object> details) {
        audit.record(new AuditEvent(actor.userId(), actor.role().name(), action, EXAM, exam.id(), exam.id(), null,
                origin.ip(), null, details));
    }

    void auditSystem(String action, Exam exam, Map<String, Object> details) {
        audit.record(new AuditEvent(null, "SYSTEM", action, EXAM, exam.id(), exam.id(), null, null, null, details));
    }
}
