package com.examplatform.identity.messaging;

import com.examplatform.identity.application.PrivacyService;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.privacy.PrivacyRequestEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** {@code identity-erasure-tracker} (ARCHITECTURE §2.5): proctoring's DEFERRED / COMPLETED reports (PRD PRV-3). */
@Component
class PrivacyTrackerListener {

    private final PrivacyService privacy;

    PrivacyTrackerListener(PrivacyService privacy) {
        this.privacy = privacy;
    }

    @KafkaListener(topics = Topics.PRIVACY_ERASURE, groupId = "identity-erasure-tracker")
    void on(EventEnvelope<PrivacyRequestEvent> event) {
        privacy.onEvent(event);
    }
}
