package com.examplatform.delivery.messaging;

import com.examplatform.delivery.application.AttemptNotifications;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Thin listener (CLAUDE.md §5 Messaging): the service dedupes and pushes in one transaction. */
@Component
class AttemptEventNotifier {

    private final AttemptNotifications notifications;

    AttemptEventNotifier(AttemptNotifications notifications) {
        this.notifications = notifications;
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "delivery-notifier", concurrency = "3")
    void on(EventEnvelope<AttemptLifecycleEvent> event) {
        notifications.handle(event);
    }
}
