package com.examplatform.proctoring.messaging;

import com.examplatform.proctoring.application.AttemptWatcher;
import com.examplatform.proctoring.application.FlagIndexer;
import com.examplatform.proctoring.application.LiveAlerts;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.events.proctoring.FlagRaised;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Thin proctoring listeners (CLAUDE.md §5 Messaging; ARCHITECTURE §2.5). */
@Component
class ProctoringListeners {

    private final FlagIndexer indexer;
    private final AttemptWatcher watcher;
    private final LiveAlerts alerts;

    ProctoringListeners(FlagIndexer indexer, AttemptWatcher watcher, LiveAlerts alerts) {
        this.indexer = indexer;
        this.watcher = watcher;
        this.alerts = alerts;
    }

    @KafkaListener(topics = Topics.TELEMETRY_FLAGGED, groupId = "proctoring-review-indexer", concurrency = "3")
    void onFlag(EventEnvelope<FlagRaised> event) {
        indexer.index(event);
    }

    @KafkaListener(topics = Topics.TELEMETRY_FLAGGED, groupId = "proctoring-alerts", concurrency = "3")
    void onAlert(EventEnvelope<FlagRaised> event) {
        alerts.onFlag(event);
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "proctoring-live", concurrency = "3")
    void onAttempt(EventEnvelope<AttemptLifecycleEvent> event) {
        watcher.onLifecycle(event);
    }
}
