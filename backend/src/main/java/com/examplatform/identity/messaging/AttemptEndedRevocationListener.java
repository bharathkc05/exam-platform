package com.examplatform.identity.messaging;

import com.examplatform.identity.application.DeferredSessions;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** PRD AUTH-7 deferred revocation; thin listener (CLAUDE.md §5 Messaging). */
@Component
class AttemptEndedRevocationListener {

    private final DeferredSessions sessions;

    AttemptEndedRevocationListener(DeferredSessions sessions) {
        this.sessions = sessions;
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "identity-session-revoker")
    void on(EventEnvelope<AttemptLifecycleEvent> event) {
        sessions.onAttemptEvent(event);
    }
}
