package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ExamRosterDao;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proctor/admin attempt commands (PRD §7.1, ATT-2, ATT-6, AUTH-6, F23; AD-8): REST with {@code Idempotency-Key},
 * a mandatory reason, an audit entry and a 409 with the current state when a concurrent command wins. Pausing is
 * for LIVE_PROCTORING exams (P4) or ADMIN; the other commands are for assigned proctors and ADMIN.
 */
@Service
public class ProctorCommandService {

    static final int MAX_EXTEND_MINUTES = 240;

    /** The attempt after a command, for the proctor UI. */
    public record ControlView(UUID attemptId, String state, Instant deadline, Instant pausedAt) {
        static ControlView of(ExamAttempt attempt) {
            return new ControlView(attempt.id(), attempt.state().name(),
                    attempt.state().isCandidateTerminal() ? null : attempt.deadlineAt(), attempt.pausedAt());
        }
    }

    private final AttemptCommands commands;
    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final ExamRosterDao roster;
    private final AttemptRuntimeDao dao;
    private final AttemptEvents events;
    private final AttemptSessions sessions;
    private final Receipts receipts;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final Clock clock;

    ProctorCommandService(AttemptCommands commands, AttemptRepository attempts, ExamRepository exams,
                          ExamRosterDao roster, AttemptRuntimeDao dao, AttemptEvents events, AttemptSessions sessions,
                          Receipts receipts, TransactionTemplate tx, UuidV7 ids, Clock clock) {
        this.commands = commands;
        this.attempts = attempts;
        this.exams = exams;
        this.roster = roster;
        this.dao = dao;
        this.events = events;
        this.sessions = sessions;
        this.receipts = receipts;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
    }

    public ControlView pause(CurrentUser actor, UUID attemptId, String reason, RequestOrigin origin) {
        return commands.run(actor, attemptId, "PAUSE", origin, () -> {
            ExamAttempt attempt = authorized(actor, attemptId, true);
            Instant now = clock.instant();
            attempt.pause(actor.userId(), reason, now);
            attempts.saveAndFlush(attempt);
            dao.insertTimeAdjustment(ids.next(), attemptId, "PAUSE", 0, reason, actor.userId(), now);
            events.publishPending(attempt);
            events.audit(actor, AttemptEvents.ATTEMPT_PAUSED, attempt, origin, reason, Map.of());
            return ControlView.of(attempt);
        });
    }

    public ControlView resume(CurrentUser actor, UUID attemptId, String reason, RequestOrigin origin) {
        return commands.run(actor, attemptId, "RESUME", origin, () -> {
            ExamAttempt attempt = authorized(actor, attemptId, false);
            Instant now = clock.instant();
            Duration paused = attempt.resume(actor.userId(), reason, now);
            attempts.saveAndFlush(attempt);
            dao.insertTimeAdjustment(ids.next(), attemptId, "RESUME", paused.toSeconds(), reason, actor.userId(), now);
            events.publishPending(attempt);
            events.audit(actor, AttemptEvents.ATTEMPT_RESUMED, attempt, origin, reason,
                    Map.of("pausedSeconds", paused.toSeconds(), "deadline", attempt.deadlineAt().toString()));
            return ControlView.of(attempt);
        });
    }

    /** PRD ATT-2/ATT-6: compensatory time, e.g. after a disconnect. */
    public ControlView extend(CurrentUser actor, UUID attemptId, int minutes, String reason, RequestOrigin origin) {
        if (minutes < 1 || minutes > MAX_EXTEND_MINUTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED,
                    "minutes must be between 1 and " + MAX_EXTEND_MINUTES);
        }
        return commands.run(actor, attemptId, "EXTEND", origin, () -> {
            ExamAttempt attempt = authorized(actor, attemptId, false);
            Instant now = clock.instant();
            attempt.extend(Duration.ofMinutes(minutes), actor.userId(), reason, now);
            attempts.saveAndFlush(attempt);
            dao.insertTimeAdjustment(ids.next(), attemptId, "EXTEND", minutes * 60L, reason, actor.userId(), now);
            events.publishPending(attempt);
            events.audit(actor, AttemptEvents.ATTEMPT_EXTENDED, attempt, origin, reason,
                    Map.of("minutes", minutes, "deadline", attempt.deadlineAt().toString()));
            return ControlView.of(attempt);
        });
    }

    /** PRD §7.1, F23: ends the attempt; proctoring opens a review case from the TERMINATED event (M8). */
    public ControlView terminate(CurrentUser actor, UUID attemptId, String reason, RequestOrigin origin) {
        ExamAttempt[] ended = new ExamAttempt[1];
        ControlView view = commands.run(actor, attemptId, "TERMINATE", origin, () -> {
            ExamAttempt attempt = authorized(actor, attemptId, false);
            attempt.terminate(actor.userId(), reason, receipts.next(), clock.instant());
            attempts.saveAndFlush(attempt);
            events.publishPending(attempt);
            events.audit(actor, AttemptEvents.ATTEMPT_TERMINATED, attempt, origin, reason, Map.of());
            ended[0] = attempt;
            return ControlView.of(attempt);
        });
        sessions.ended(attemptId, ended[0].activeSessionId());
        return view;
    }

    /** PRD AUTH-6: unblocks a candidate whose old session still holds the lock. Audited. */
    public ControlView releaseLock(CurrentUser actor, UUID attemptId, RequestOrigin origin) {
        return tx.execute(s -> {
            ExamAttempt attempt = authorized(actor, attemptId, false);
            boolean released = sessions.forceRelease(attemptId);
            events.audit(actor, AttemptEvents.LOCK_FORCE_RELEASED, attempt, origin, null, Map.of("released", released));
            return ControlView.of(attempt);
        });
    }

    /** ADMIN always; PROCTOR only when assigned, and for pause only on LIVE_PROCTORING exams (PRD §7.1). */
    private ExamAttempt authorized(CurrentUser actor, UUID attemptId, boolean pausing) {
        ExamAttempt attempt = attempts.findById(attemptId).orElseThrow(() -> ApiException.notFound("Attempt not found"));
        if (actor.role() == Role.ADMIN) {
            return attempt;
        }
        if (actor.role() != Role.PROCTOR || !roster.isAssignedProctor(attempt.examId(), actor.userId(), attempt.userId())) {
            throw ApiException.notFound("Attempt not found");
        }
        if (pausing) {
            Exam exam = exams.findById(attempt.examId()).orElseThrow();
            if (!exam.capabilities().has(ProctoringCapability.LIVE_PROCTORING)) {
                throw ApiException.forbidden("Proctors can pause only live-proctored exams; ask an admin");
            }
        }
        return attempt;
    }
}
