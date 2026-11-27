package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.proctoring.persistence.ReviewCaseRepository;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code proctoring-live} (ARCHITECTURE §2.5): a terminated attempt always gets a review case (PRD §7.1 side effect),
 * and an ended attempt's case records the submission time used by the queue order (REV-2). Live tiles join in the live
 * proctoring milestone.
 */
@Service
public class AttemptWatcher {

    static final String GROUP = "proctoring-live";

    private final ProcessedEventGuard guard;
    private final RiskService risk;
    private final ReviewCaseRepository cases;
    private final ReviewEvents events;
    private final Clock clock;

    AttemptWatcher(ProcessedEventGuard guard, RiskService risk, ReviewCaseRepository cases, ReviewEvents events,
                   Clock clock) {
        this.guard = guard;
        this.risk = risk;
        this.cases = cases;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public void onLifecycle(EventEnvelope<AttemptLifecycleEvent> envelope) {
        AttemptLifecycleEvent event = envelope.payload();
        if (!guard.firstTime(GROUP, envelope.eventId()) || !event.kind().endsAttempt()) {
            return;
        }
        if (event.kind() == AttemptLifecycleEvent.Kind.TERMINATED) {
            ReviewCase reviewCase = risk.ensureCase(event.attemptId(), event.examId(), clock.instant());
            reviewCase.attemptEnded(event.at());
            events.auditSystem(ReviewEvents.CASE_OPENED_MANUALLY, reviewCase, "ATTEMPT_TERMINATED");
        } else {
            cases.findByAttemptId(event.attemptId()).ifPresent(c -> c.attemptEnded(event.at()));
        }
    }
}
