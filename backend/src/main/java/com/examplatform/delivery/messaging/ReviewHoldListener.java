package com.examplatform.delivery.messaging;

import com.examplatform.delivery.application.ReviewHolds;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.proctoring.ReviewCaseEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** {@code delivery-review-holds}: thin listener (CLAUDE.md §5 Messaging). */
@Component
class ReviewHoldListener {

    private final ReviewHolds holds;

    ReviewHoldListener(ReviewHolds holds) {
        this.holds = holds;
    }

    @KafkaListener(topics = Topics.REVIEW_LIFECYCLE, groupId = "delivery-review-holds", concurrency = "2")
    void on(EventEnvelope<ReviewCaseEvent> event) {
        holds.handle(event);
    }
}
