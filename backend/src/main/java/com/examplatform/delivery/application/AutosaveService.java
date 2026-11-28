package com.examplatform.delivery.application;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.answer.AnswerRules;
import com.examplatform.delivery.domain.answer.InvalidAnswerException;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.DeadlinePolicy;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotent autosave (PRD SAV-1, SAV-4, SAV-5, SAV-7; ARCHITECTURE §4.2). The answer is validated against the
 * snapshot, then stored by one guarded upsert where the highest {@code clientSeq} wins; the acknowledgment is
 * returned only after the commit (invariant 3). A save that does not land is diagnosed: a duplicate is acked, a
 * save after deadline + grace goes to {@code late_answer_submissions} with LATE_SYNC_REJECTED, anything else is a
 * 409 with the attempt's state.
 */
@Service
public class AutosaveService {

    private final AttemptRuntimeDao dao;
    private final SnapshotStore store;
    private final AttemptEvents events;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final MeterRegistry meters;
    private final Clock clock;

    AutosaveService(AttemptRuntimeDao dao, SnapshotStore store, AttemptEvents events, RateLimiter rateLimiter,
                    TransactionTemplate tx, UuidV7 ids, JsonMapper json, MeterRegistry meters, Clock clock) {
        this.dao = dao;
        this.store = store;
        this.events = events;
        this.rateLimiter = rateLimiter;
        this.tx = tx;
        this.ids = ids;
        this.json = json;
        this.meters = meters;
        this.clock = clock;
    }

    /** PRD SAV-1..5. Timed as {@code exam.answer.save.latency{outcome}} (NFR-2: ack p95 ≤ 300 ms). */
    public AttemptViews.SaveAck save(CurrentUser user, UUID attemptId, String itemKey, long clientSeq,
                                     AnswerPayload payload, RequestOrigin origin) {
        Timer.Sample sample = Timer.start(meters);
        String outcome = "error";
        try {
            AttemptViews.SaveAck ack = doSave(user, attemptId, itemKey, clientSeq, payload, origin);
            outcome = "acked";
            return ack;
        } catch (ApiException e) {
            outcome = "rejected";
            throw e;
        } finally {
            sample.stop(meters.timer("exam.answer.save.latency", "outcome", outcome));
        }
    }

    private AttemptViews.SaveAck doSave(CurrentUser user, UUID attemptId, String itemKey, long clientSeq,
                                        AnswerPayload payload, RequestOrigin origin) {
        if (clientSeq < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.INVALID_ANSWER, "clientSeq must be positive");
        }
        AttemptRuntimeDao.AttemptGate gate = dao.gate(attemptId)
                .filter(g -> g.userId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
        rateLimiter.check(RateLimitPolicy.SAVE, attemptId.toString());
        Instant receivedAt = clock.instant();

        SnapshotContent snapshot = store.snapshot(attemptId).orElseThrow(() -> ApiException.conflict(
                ErrorCodes.ATTEMPT_NOT_IN_PROGRESS, "The exam has not started", gate.status()));
        SnapshotContent.Item item = snapshot.item(itemKey).orElse(null);
        if (item == null) {
            events.auditForgedAnswer(user, attemptId, gate.examId(), origin);
            throw reject(ErrorCodes.INVALID_ANSWER, "Unknown item", "item_not_in_snapshot");
        }
        boolean answered;
        try {
            int blanks = item.type() == QuestionType.FILL_BLANK
                    ? store.questionView(item.questionVersionId()).blankCount() : 0;
            answered = AnswerRules.validate(item, blanks, payload);
        } catch (InvalidAnswerException e) {
            throw reject(ErrorCodes.INVALID_ANSWER, e.getMessage(), "invalid_payload");
        }
        int section = sectionOf(snapshot, itemKey);
        String payloadJson = json.writeValueAsString(payload);

        OptionalLong stored = tx.execute(s -> {
            OptionalLong won = dao.upsertAnswer(attemptId, user.sessionId(), section, itemKey, item.paperItemId(),
                    clientSeq, payloadJson, answered, receivedAt, DeadlinePolicy.SAVE_GRACE);
            won.ifPresent(seq -> dao.insertRevision(attemptId, itemKey, seq, payloadJson, receivedAt));
            return won;
        });
        if (stored != null && stored.isPresent()) {
            meters.counter("exam.answer.save.accepted").increment();
            return new AttemptViews.SaveAck(itemKey, stored.getAsLong(), receivedAt);
        }
        return diagnose(user, attemptId, itemKey, clientSeq, payloadJson, section, receivedAt);
    }

    private AttemptViews.SaveAck diagnose(CurrentUser user, UUID attemptId, String itemKey, long clientSeq,
                                          String payloadJson, int section, Instant receivedAt) {
        OptionalLong existing = dao.storedSeq(attemptId, itemKey);
        if (existing.isPresent() && existing.getAsLong() >= clientSeq) {
            return new AttemptViews.SaveAck(itemKey, existing.getAsLong(), receivedAt); // duplicate or stale
        }
        AttemptRuntimeDao.AttemptGate gate = dao.gate(attemptId).orElseThrow();
        AttemptState state = AttemptState.valueOf(gate.status());
        boolean live = state.isLive();
        if (live && !user.sessionId().equals(gate.activeSessionId())) {
            throw rejectState(ErrorCodes.SESSION_REVOKED, "This exam continued on another device", state,
                    "session_revoked");
        }
        boolean pastGrace = gate.deadlineAt() != null && !DeadlinePolicy.withinGrace(receivedAt, gate.deadlineAt());
        if (state.isCandidateTerminal() || (state == AttemptState.IN_PROGRESS && pastGrace)) {
            recordLate(attemptId, gate, itemKey, clientSeq, payloadJson, receivedAt);
            throw rejectState(ErrorCodes.ATTEMPT_CLOSED, "The attempt no longer accepts answers", state, "late");
        }
        throw switch (state) {
            case PAUSED_BY_PROCTOR -> rejectState(ErrorCodes.ATTEMPT_PAUSED, "The exam is paused", state, "paused");
            case IN_PROGRESS -> rejectState(ErrorCodes.SECTION_LOCKED,
                    section < gate.currentSection() ? "That section is locked" : "That section is not open yet",
                    state, "section_locked");
            case NOT_STARTED, READY -> rejectState(ErrorCodes.ATTEMPT_NOT_IN_PROGRESS, "The exam has not started",
                    state, "not_started");
            case SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED ->
                    new IllegalStateException("terminal states are handled above");
        };
    }

    /** PRD SAV-5: kept with its receipt time for the examiner; never merged automatically. */
    private void recordLate(UUID attemptId, AttemptRuntimeDao.AttemptGate gate, String itemKey, long clientSeq,
                            String payloadJson, Instant receivedAt) {
        tx.executeWithoutResult(s -> {
            dao.insertLateAnswer(ids.next(), attemptId, itemKey, clientSeq, payloadJson, receivedAt);
            events.flag(attemptId, gate.examId(), gate.userId(), AttemptEvents.FLAG_LATE_SYNC_REJECTED,
                    Map.of("itemKey", itemKey));
        });
    }

    private static int sectionOf(SnapshotContent snapshot, String itemKey) {
        return snapshot.sections().stream()
                .filter(s -> s.items().stream().anyMatch(i -> i.itemKey().equals(itemKey)))
                .findFirst().orElseThrow().ordinal();
    }

    private ApiException reject(String code, String detail, String reason) {
        meters.counter("exam.answer.save.rejected", "reason", reason).increment();
        return new ApiException(HttpStatus.BAD_REQUEST, code, detail);
    }

    private ApiException rejectState(String code, String detail, AttemptState state, String reason) {
        meters.counter("exam.answer.save.rejected", "reason", reason).increment();
        return ApiException.conflict(code, detail, state.name());
    }
}
