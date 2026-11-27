package com.examplatform.proctoring.messaging;

import com.examplatform.proctoring.application.AttemptWatcher;
import com.examplatform.proctoring.application.FlagIndexer;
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

    ProctoringListeners(FlagIndexer indexer, AttemptWatcher watcher) {
        this.indexer = indexer;
        this.watcher = watcher;
    }

    @KafkaListener(topics = Topics.TELEMETRY_FLAGGED, groupId = "proctoring-review-indexer", concurrency = "3")
    void onFlag(EventEnvelope<FlagRaised> event) {
        indexer.index(event);
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "proctoring-live", concurrency = "3")
    void onAttempt(EventEnvelope<AttemptLifecycleEvent> event) {
        watcher.onLifecycle(event);
    }
}
