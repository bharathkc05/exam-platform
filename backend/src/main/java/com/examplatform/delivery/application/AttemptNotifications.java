package com.examplatform.delivery.application;

import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.messaging.WsFanout;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code delivery-notifier} (ARCHITECTURE §2.5): pushes attempt changes to the candidate's
 * {@code /user/queue/attempt-events} through the cross-node fan-out (AD-9), e.g. AUTO_SUBMITTED while the browser
 * is open, or TIME_UPDATED after an extension (PRD ACC-4, ATT-5).
 */
@Service
public class AttemptNotifications {

    static final String GROUP = "delivery-notifier";
    static final String DESTINATION = "/queue/attempt-events";

    /** ARCHITECTURE §6.3 payload; carries no reason text (it may contain proctor notes). */
    public record AttemptEventPush(String type, UUID attemptId, Instant at, Instant deadline) {
    }

    private final ProcessedEventGuard guard;
    private final WsFanout fanout;

    AttemptNotifications(ProcessedEventGuard guard, WsFanout fanout) {
        this.guard = guard;
        this.fanout = fanout;
    }

    @Transactional
    public void handle(EventEnvelope<AttemptLifecycleEvent> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        AttemptLifecycleEvent event = envelope.payload();
        // GRD-6: a regrade (GRADED with a reason) tells the candidate their result may have changed.
        boolean regraded = event.kind() == AttemptLifecycleEvent.Kind.GRADED && event.reason() != null;
        (regraded ? Optional.of("RESULT_UPDATED") : pushType(event.kind())).ifPresent(type -> fanout.publishToUser(event.userId().toString(), DESTINATION,
                new AttemptEventPush(type, event.attemptId(), event.at(), event.deadline())));
    }

    static Optional<String> pushType(AttemptLifecycleEvent.Kind kind) {
        return switch (kind) {
            case PAUSED, RESUMED, TERMINATED, AUTO_SUBMITTED, SUBMITTED -> Optional.of(kind.name());
            case EXTENDED -> Optional.of("TIME_UPDATED");
            case STARTED, GRADING_STARTED, GRADED -> Optional.empty();
        };
    }
}
