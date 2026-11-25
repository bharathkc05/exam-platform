package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.attempt.StartContext;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Candidate attempt runtime (PRD ATT-1..9, AUTH-6, SAV-6; ARCHITECTURE §4.1): start and resume behind the
 * single-session lock, rehydration, sections, submit and heartbeat. Answers are saved by {@link AutosaveService}.
 */
@Service
public class AttemptService {

    private final AttemptCommands commands;
    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final AttemptRuntimeDao dao;
    private final AttemptSessions sessions;
    private final AttemptEvents events;
    private final AttemptContent content;
    private final SnapshotStore store;
    private final SystemCheckService systemCheck;
    private final AccessCodes accessCodes;
    private final Receipts receipts;
    private final IdentityFacade identity;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    AttemptService(AttemptCommands commands, AttemptRepository attempts, ExamRepository exams, AttemptRuntimeDao dao,
                   AttemptSessions sessions, AttemptEvents events, AttemptContent content, SnapshotStore store,
                   SystemCheckService systemCheck, AccessCodes accessCodes, Receipts receipts,
                   IdentityFacade identity, RateLimiter rateLimiter, TransactionTemplate tx, JsonMapper json,
                   Clock clock) {
        this.commands = commands;
        this.attempts = attempts;
        this.exams = exams;
        this.dao = dao;
        this.sessions = sessions;
        this.events = events;
        this.content = content;
        this.store = store;
        this.systemCheck = systemCheck;
        this.accessCodes = accessCodes;
        this.receipts = receipts;
        this.identity = identity;
        this.rateLimiter = rateLimiter;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    /**
     * {@code POST /start}. READY → IN_PROGRESS under the ATT-1 guards; on a running attempt it resumes the session
     * instead: same browser session → plain resume, a different one after the lock expired → takeover with
     * DEVICE_CHANGE (PRD AUTH-6, §6.2).
     */
    public AttemptViews.Started start(CurrentUser user, UUID attemptId, String accessCode, RequestOrigin origin) {
        ExamAttempt current = tx.execute(s -> commands.owned(attemptId, user));
        Exam exam = exam(current.examId());
        switch (current.state()) {
            case NOT_STARTED -> throw ApiException.conflict(ErrorCodes.CHECK_REQUIRED,
                    "Complete the system check first", current.state().name());
            case SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED -> throw ApiException.conflict(
                    ErrorCodes.ATTEMPT_CLOSED, "This attempt has ended", current.state().name());
            case READY -> requireAccessCode(exam, attemptId, accessCode, current);
            case IN_PROGRESS, PAUSED_BY_PROCTOR -> {
                // resume: no access code, the candidate already proved it
            }
        }
        AttemptSessions.Acquired lock = sessions.acquire(attemptId, user.sessionId());
        if (lock == AttemptSessions.Acquired.HELD_ELSEWHERE) {
            throw ApiException.conflict(ErrorCodes.EXAM_OPEN_ELSEWHERE, "Exam open on another device",
                    current.state().name());
        }
        try {
            commands.run(user, attemptId, "START", origin, () -> {
                ExamAttempt attempt = commands.owned(attemptId, user);
                Instant now = clock.instant();
                if (attempt.state() == AttemptState.READY) {
                    begin(user, attempt, exam, origin, now);
                } else if (attempt.bindSession(user.sessionId(), now)) {
                    events.flag(attempt, AttemptEvents.FLAG_DEVICE_CHANGE, Map.of());
                    events.audit(user, AttemptEvents.ATTEMPT_RESUMED_SESSION, attempt, origin, null, Map.of());
                    attempts.saveAndFlush(attempt);
                }
                return null;
            });
        } catch (RuntimeException e) {
            if (lock == AttemptSessions.Acquired.ACQUIRED && current.state() == AttemptState.READY) {
                sessions.release(attemptId, user.sessionId());
            }
            throw e;
        }
        sessions.beat(attemptId);
        return tx.execute(s -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            SnapshotContent snapshot = snapshot(attempt);
            AttemptViews.Section section = attempt.state() == AttemptState.IN_PROGRESS
                    ? content.section(AttemptContent.sectionAt(attempt.currentSection()).apply(snapshot), attempt)
                    : null;
            return new AttemptViews.Started(stateView(attempt, exam, snapshot, origin), section);
        });
    }

    private void begin(CurrentUser user, ExamAttempt attempt, Exam exam, RequestOrigin origin, Instant now) {
        if (!exam.acceptsCandidates()) {
            throw ApiException.conflict(ErrorCodes.OUTSIDE_ENTRY_WINDOW, "This exam is not open",
                    attempt.state().name());
        }
        if (!systemCheck.consentAccepted(attempt.id(), exam)) {
            throw ApiException.conflict(ErrorCodes.CONSENT_REQUIRED, "Consent is required for this exam",
                    attempt.state().name());
        }
        SnapshotContent snapshot = store.snapshot(attempt.id()).orElseThrow(() -> ApiException.conflict(
                ErrorCodes.SNAPSHOT_NOT_READY, "Your paper is being prepared; try again in a minute",
                attempt.state().name()));
        AttemptRuntimeDao.Accommodation accommodation = dao.accommodation(exam.id(), attempt.userId())
                .orElse(new AttemptRuntimeDao.Accommodation(0, false));
        Integer firstSection = snapshot.sections().getFirst().durationSeconds();
        attempt.start(new StartContext(exam.window().entryOpensAt(), exam.window().entryClosesAt(),
                exam.window().hardCloseAt(), exam.window().duration(),
                Duration.ofSeconds(accommodation.extraSeconds()), accommodation.accessibilityMode(),
                firstSection == null ? null : Duration.ofSeconds(firstSection), user.sessionId()), now);
        attempts.saveAndFlush(attempt);
        events.publishPending(attempt);
        events.audit(user, AttemptEvents.ATTEMPT_STARTED, attempt, origin, null,
                Map.of("deadline", attempt.deadlineAt().toString(), "extraSeconds", attempt.extra().toSeconds()));
    }

    private void requireAccessCode(Exam exam, UUID attemptId, String accessCode, ExamAttempt current) {
        if (!exam.hasAccessCode()) {
            return;
        }
        rateLimiter.check(RateLimitPolicy.ACCESS_CODE, attemptId.toString());
        if (!accessCodes.matches(accessCode, exam.accessCodeHash())) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, ErrorCodes.ACCESS_CODE_INVALID,
                    "The access code is not correct", current.state().name());
        }
    }

    /** {@code GET /state}: rehydration (PRD SAV-6). A running attempt answers only its bound session. */
    public AttemptViews.StateView state(CurrentUser user, UUID attemptId, RequestOrigin origin) {
        return tx.execute(s -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            requireBoundIfLive(attempt, user);
            Exam exam = exam(attempt.examId());
            return stateView(attempt, exam, store.snapshot(attemptId).orElse(null), origin);
        });
    }

    /** PRD ATT-3, ATT-7: the current section, or an earlier (locked) one read-only. */
    public AttemptViews.Section section(CurrentUser user, UUID attemptId, int ordinal) {
        return tx.execute(s -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            requireRunning(attempt, user);
            if (ordinal < 1 || ordinal > attempt.currentSection()) {
                throw ApiException.conflict(ErrorCodes.SECTION_LOCKED, "That section is not open yet",
                        attempt.state().name());
            }
            return content.section(AttemptContent.sectionAt(ordinal).apply(snapshot(attempt)), attempt);
        });
    }

    /** PRD ATT-3: the candidate leaves the current section; it locks and the next one opens. */
    public AttemptViews.Started leaveSection(CurrentUser user, UUID attemptId, int ordinal, RequestOrigin origin) {
        return commands.run(user, attemptId, "LEAVE_SECTION", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            requireRunning(attempt, user);
            if (ordinal != attempt.currentSection()) {
                throw ApiException.conflict(ErrorCodes.SECTION_LOCKED, "Only the current section can be left",
                        attempt.state().name());
            }
            Exam exam = exam(attempt.examId());
            SnapshotContent snapshot = snapshot(attempt);
            advance(attempt, exam, snapshot, clock.instant());
            attempts.saveAndFlush(attempt);
            events.audit(user, AttemptEvents.SECTION_ADVANCED, attempt, origin, null,
                    Map.of("from", ordinal, "to", attempt.currentSection()));
            return new AttemptViews.Started(stateView(attempt, exam, snapshot, origin),
                    content.section(AttemptContent.sectionAt(attempt.currentSection()).apply(snapshot), attempt));
        });
    }

    static void advance(ExamAttempt attempt, Exam exam, SnapshotContent snapshot, Instant now) {
        Integer next = snapshot.sections().stream().filter(s -> s.ordinal() == attempt.currentSection() + 1)
                .findFirst().map(SnapshotContent.Section::durationSeconds).orElse(null);
        attempt.advanceSection(snapshot.sections().size(), next == null ? null : Duration.ofSeconds(next),
                exam.window().duration(), now);
    }

    /**
     * {@code POST /submit} (PRD ATT-8/9): IN_PROGRESS → SUBMITTED with a receipt. Repeating it on an ended attempt
     * returns the existing receipt, so a retried submit is harmless.
     */
    public AttemptViews.Receipt submit(CurrentUser user, UUID attemptId, RequestOrigin origin) {
        AttemptViews.Receipt receipt = commands.run(user, attemptId, "SUBMIT", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            if (attempt.state().isCandidateTerminal() && attempt.receiptId() != null) {
                return receipt(attempt);
            }
            requireBoundIfLive(attempt, user);
            attempt.submit(receipts.next(), clock.instant());
            attempts.saveAndFlush(attempt);
            events.publishPending(attempt);
            events.audit(user, AttemptEvents.ATTEMPT_SUBMITTED, attempt, origin, null,
                    Map.of("receiptId", attempt.receiptId()));
            return receipt(attempt);
        });
        sessions.ended(attemptId, user.sessionId());
        return receipt;
    }

    /** STOMP heartbeat (ARCHITECTURE §4.1, §6.3): renews the lock and returns server time and deadlines. */
    public AttemptViews.HeartbeatAck heartbeat(CurrentUser user, UUID attemptId, String clientInstanceId, long seq) {
        ExamAttempt attempt = tx.execute(s -> commands.owned(attemptId, user));
        boolean valid = true;
        if (attempt.state().isLive()) {
            valid = user.sessionId().equals(attempt.activeSessionId()) && sessions.renew(attemptId, user.sessionId());
            if (valid) {
                sessions.beat(attemptId);
            }
        }
        return new AttemptViews.HeartbeatAck(clientInstanceId, seq, valid, clock.instant(), attempt.state(),
                attempt.state().isCandidateTerminal() ? null : attempt.deadlineAt(), attempt.sectionDeadlineAt(),
                attempt.currentSection());
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    AttemptViews.StateView stateView(ExamAttempt attempt, Exam exam, SnapshotContent snapshot, RequestOrigin origin) {
        List<AttemptViews.AckedAnswer> answers = dao.answers(attempt.id()).stream()
                .map(a -> new AttemptViews.AckedAnswer(a.itemKey(), a.clientSeq(),
                        json.readValue(a.payload(), AnswerPayload.class), a.answered()))
                .toList();
        UserSummary me = identity.summaries(List.of(attempt.userId())).stream().findFirst().orElse(null);
        return new AttemptViews.StateView(attempt.id(), exam.id(), exam.title(), exam.settings().instructions(),
                attempt.state(), clock.instant(), attempt.startedAt(),
                attempt.state().isCandidateTerminal() ? null : attempt.deadlineAt(), attempt.sectionDeadlineAt(),
                attempt.currentSection(),
                snapshot == null ? List.of() : content.summaries(snapshot, attempt, exam.window().duration()),
                answers, List.copyOf(exam.capabilities().values()),
                new AttemptViews.Display(exam.spotlightEnabled() && !accessibility(attempt, exam),
                        exam.spotlightRadiusPx(), accessibility(attempt, exam)),
                new AttemptViews.Watermark(me == null ? null : me.fullName(), me == null ? null : me.externalId(),
                        origin.ip()),
                attempt.receiptId(), attempt.submittedAt());
    }

    /** Before the start the accommodation lives on the roster; from the start it is copied onto the attempt. */
    private boolean accessibility(ExamAttempt attempt, Exam exam) {
        return attempt.startedAt() != null ? attempt.accessibilityMode()
                : dao.accommodation(exam.id(), attempt.userId()).map(AttemptRuntimeDao.Accommodation::accessibilityMode)
                        .orElse(false);
    }

    private static AttemptViews.Receipt receipt(ExamAttempt attempt) {
        return new AttemptViews.Receipt(attempt.id(), attempt.state(), attempt.receiptId(), attempt.submittedAt());
    }

    /** PRD AUTH-6: a session that lost the lock is disconnected on its next request. */
    private static void requireBoundIfLive(ExamAttempt attempt, CurrentUser user) {
        if (attempt.state().isLive() && !user.sessionId().equals(attempt.activeSessionId())) {
            throw ApiException.conflict(ErrorCodes.SESSION_REVOKED, "This exam continued on another device",
                    attempt.state().name());
        }
    }

    /** Content is visible only while running in the bound session; a pause hides it (PRD §7.1). */
    private static void requireRunning(ExamAttempt attempt, CurrentUser user) {
        requireBoundIfLive(attempt, user);
        switch (attempt.state()) {
            case IN_PROGRESS -> {
            }
            case PAUSED_BY_PROCTOR -> throw ApiException.conflict(ErrorCodes.ATTEMPT_PAUSED,
                    "The exam is paused by a proctor", attempt.state().name());
            case SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED -> throw ApiException.conflict(
                    ErrorCodes.ATTEMPT_CLOSED, "This attempt has ended", attempt.state().name());
            case NOT_STARTED, READY -> throw ApiException.conflict(ErrorCodes.ATTEMPT_NOT_IN_PROGRESS,
                    "The exam has not started", attempt.state().name());
        }
    }

    private SnapshotContent snapshot(ExamAttempt attempt) {
        return store.snapshot(attempt.id()).orElseThrow(() -> new IllegalStateException(
                "Running attempt " + attempt.id() + " has no snapshot"));
    }

    private Exam exam(UUID examId) {
        return exams.findById(examId).orElseThrow(() -> ApiException.notFound("Exam not found"));
    }
}
