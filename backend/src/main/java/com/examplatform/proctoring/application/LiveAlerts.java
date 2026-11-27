package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.FlagCode;
import com.examplatform.proctoring.domain.Severity;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code proctoring-alerts} (ARCHITECTURE §2.5): flags of severity MEDIUM or above become live alerts on
 * {@code /topic/exams/{examId}/alerts} for the proctors watching the exam (PRD LIV-2 "live alerts"). Alerts inform;
 * they never act on the attempt (invariant 6).
 */
@Service
public class LiveAlerts {

    static final String GROUP = "proctoring-alerts";

    private final ProcessedEventGuard guard;
    private final LiveDeltas push;

    LiveAlerts(ProcessedEventGuard guard, LiveDeltas push) {
        this.guard = guard;
        this.push = push;
    }

    @Transactional
    public void onFlag(EventEnvelope<FlagRaised> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        FlagRaised flag = envelope.payload();
        code(flag.code()).filter(c -> c.severity().compareTo(Severity.MEDIUM) >= 0).ifPresent(c ->
                push.toTopic(LiveDeltas.alerts(flag.examId()), new LiveViews.AlertPush("FLAG", flag.attemptId(), c.name(),
                        c.severity().name(), flag.serverTime())));
    }

    private static Optional<FlagCode> code(String name) {
        try {
            return Optional.of(FlagCode.valueOf(name));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
