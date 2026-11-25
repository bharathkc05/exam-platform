package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD ACC-4, F24: an extra-time increase for a candidate whose attempt is running recomputes its deadline (and the
 * running section's) in the caller's transaction; the client picks it up from the TIME_UPDATED push or the next
 * heartbeat.
 */
@Component
class AccommodationSync {

    private final AttemptRepository attempts;
    private final AttemptRuntimeDao dao;
    private final SnapshotStore store;
    private final AttemptEvents events;
    private final UuidV7 ids;
    private final Clock clock;

    AccommodationSync(AttemptRepository attempts, AttemptRuntimeDao dao, SnapshotStore store, AttemptEvents events,
                      UuidV7 ids, Clock clock) {
        this.attempts = attempts;
        this.dao = dao;
        this.store = store;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void apply(CurrentUser actor, Exam exam, UUID userId, int extraSeconds, RequestOrigin origin) {
        attempts.findByExamIdAndUserId(exam.id(), userId)
                .filter(attempt -> attempt.state().isLive())
                .ifPresent(attempt -> recompute(actor, exam, attempt, Duration.ofSeconds(extraSeconds), origin));
    }

    private void recompute(CurrentUser actor, Exam exam, ExamAttempt attempt, Duration extra, RequestOrigin origin) {
        Instant now = clock.instant();
        Duration before = attempt.extra();
        Duration section = store.snapshot(attempt.id())
                .flatMap(s -> s.sections().stream().filter(x -> x.ordinal() == attempt.currentSection()).findFirst())
                .map(SnapshotContent.Section::durationSeconds)
                .map(Duration::ofSeconds).orElse(null);
        if (!attempt.applyExtraTime(extra, section, exam.window().duration(), actor.userId(), now)) {
            return;
        }
        attempts.saveAndFlush(attempt);
        dao.insertTimeAdjustment(ids.next(), attempt.id(), "ACCOMMODATION", extra.minus(before).toSeconds(),
                "accommodation", actor.userId(), now);
        events.publishPending(attempt);
        events.audit(actor, AttemptEvents.ATTEMPT_DEADLINE_RECOMPUTED, attempt, origin, "ACCOMMODATION",
                Map.of("extraSeconds", extra.toSeconds(), "deadline", attempt.deadlineAt().toString()));
    }
}
