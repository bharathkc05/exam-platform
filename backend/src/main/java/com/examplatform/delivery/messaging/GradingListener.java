package com.examplatform.delivery.messaging;

import com.examplatform.delivery.application.GradingOrchestrator;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** {@code delivery-grading} (ARCHITECTURE §2.5): grade on SUBMITTED / AUTO_SUBMITTED / TERMINATED. */
@Component
class GradingListener {

    private final GradingOrchestrator grading;

    GradingListener(GradingOrchestrator grading) {
        this.grading = grading;
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "delivery-grading", concurrency = "3")
    void on(EventEnvelope<AttemptLifecycleEvent> event) {
        grading.onLifecycle(event);
    }
}
