package com.examplatform.delivery.application;

import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.proctoring.ReviewCaseEvent;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code delivery-review-holds} (ARCHITECTURE §2.5, AD-10): an open or reopened review case withholds the attempt's
 * result ("Under review", RES-1); resolution lifts the hold and an INVALIDATED outcome marks the attempt invalidated
 * (GRD-7). Neither changes the attempt's state or score (FLG-4).
 */
@Service
public class ReviewHolds {

    static final String GROUP = "delivery-review-holds";

    private final ProcessedEventGuard guard;
    private final AttemptRepository attempts;

    ReviewHolds(ProcessedEventGuard guard, AttemptRepository attempts) {
        this.guard = guard;
        this.attempts = attempts;
    }

    @Transactional
    public void handle(EventEnvelope<ReviewCaseEvent> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        ReviewCaseEvent event = envelope.payload();
        attempts.findById(event.attemptId()).ifPresent(attempt -> {
            switch (event.kind()) {
                case OPENED -> attempt.holdForReview(true);
                case REOPENED -> {
                    attempt.holdForReview(true);
                    attempt.clearInvalidation();
                }
                case RESOLVED -> {
                    attempt.holdForReview(false);
                    if ("INVALIDATED".equals(event.outcome())) {
                        attempt.invalidate();
                    }
                }
                case BAND_CHANGED -> {
                    // band changes do not affect holds
                }
            }
        });
    }
}
