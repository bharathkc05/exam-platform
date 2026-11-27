package com.examplatform.proctoring.messaging;

import com.examplatform.proctoring.application.AttemptWatcher;
import com.examplatform.proctoring.application.FlagIndexer;
import com.examplatform.proctoring.application.LiveAlerts;
import com.examplatform.proctoring.application.PrivacyWorker;
import com.examplatform.proctoring.application.RetentionService;
import com.examplatform.shared.events.exam.ExamLifecycleEvent;
import com.examplatform.shared.events.privacy.PrivacyRequestEvent;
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
    private final RetentionService retention;
    private final PrivacyWorker privacy;

    ProctoringListeners(FlagIndexer indexer, AttemptWatcher watcher, LiveAlerts alerts, RetentionService retention,
                        PrivacyWorker privacy) {
        this.indexer = indexer;
        this.watcher = watcher;
        this.alerts = alerts;
        this.retention = retention;
        this.privacy = privacy;
    }

    @KafkaListener(topics = Topics.EXAM_LIFECYCLE, groupId = "proctoring-retention")
    void onExam(EventEnvelope<ExamLifecycleEvent> event) {
        retention.onExamLifecycle(event);
    }

    @KafkaListener(topics = Topics.PRIVACY_ERASURE, groupId = "proctoring-erasure")
    void onPrivacy(EventEnvelope<PrivacyRequestEvent> event) {
        privacy.onRequest(event);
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
