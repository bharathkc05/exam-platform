package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.proctoring.domain.FlagCode;
import com.examplatform.proctoring.domain.ReviewCase;
import com.examplatform.proctoring.persistence.EvidenceDao;
import com.examplatform.proctoring.persistence.ProctorMessageDao;
import com.examplatform.proctoring.persistence.ReviewDao;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.storage.ObjectStorage;
import com.examplatform.shared.storage.PresignedPost;
import com.examplatform.shared.storage.StoredObject;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Live proctor actions that belong to proctoring (PRD LIV-3, LIV-5, LIV-7): warnings (which raise PROCTOR_WARNING),
 * non-flagging messages, notes on the review case, raised hands, and "Capture now" evidence. Pause, resume, extend and
 * terminate stay in delivery (they change the attempt). Every action is audited; message text never goes into the
 * audit details or logs. Nothing here changes scores or attempt state (invariant 6).
 */
@Service
public class ProctorActionService {

    static final String PROCTOR_WARNED = "PROCTOR_WARNED";
    static final String PROCTOR_MESSAGED = "PROCTOR_MESSAGED";
    static final String WARNING_ACKNOWLEDGED = "WARNING_ACKNOWLEDGED";
    static final String HAND_RAISED = "HAND_RAISED";
    static final String HAND_DISMISSED = "HAND_DISMISSED";
    static final String EVIDENCE_CAPTURED = "EVIDENCE_CAPTURED";
    static final String EVIDENCE_VIEWED = "EVIDENCE_VIEWED";
    static final int MAX_MESSAGE = 500;
    static final int MAX_HAND = 200;
    static final int MAX_CAPTURE_BYTES = 512_000;
    static final Duration UPLOAD_TTL = Duration.ofSeconds(60);
    static final Duration VIEW_TTL = Duration.ofMinutes(5);
    private static final Set<String> FEEDS = Set.of("webcam", "screen");

    private final ProctorMessageDao messages;
    private final EvidenceDao evidence;
    private final RiskFlagDao flags;
    private final RiskService risk;
    private final ReviewDao reviews;
    private final ExamQueryFacade exams;
    private final AttemptQueryFacade attempts;
    private final ObjectStorage storage;
    private final RateLimiter rateLimiter;
    private final OutboxWriter outbox;
    private final AuditTrail audit;
    private final LiveDeltas push;
    private final UuidV7 ids;
    private final tools.jackson.databind.json.JsonMapper json;
    private final Clock clock;

    ProctorActionService(ProctorMessageDao messages, EvidenceDao evidence, RiskFlagDao flags, RiskService risk,
                         ReviewDao reviews, ExamQueryFacade exams, AttemptQueryFacade attempts, ObjectStorage storage,
                         RateLimiter rateLimiter, OutboxWriter outbox, AuditTrail audit, LiveDeltas push, UuidV7 ids,
                         tools.jackson.databind.json.JsonMapper json, Clock clock) {
        this.messages = messages;
        this.evidence = evidence;
        this.flags = flags;
        this.risk = risk;
        this.reviews = reviews;
        this.exams = exams;
        this.attempts = attempts;
        this.storage = storage;
        this.rateLimiter = rateLimiter;
        this.outbox = outbox;
        this.audit = audit;
        this.push = push;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    // ---- proctor → candidate -----------------------------------------------------------------------------

    /** PRD LIV-3 Warn: a modal the candidate must acknowledge; raises PROCTOR_WARNING. */
    @Transactional
    public LiveViews.Message warn(CurrentUser actor, UUID attemptId, String body, RequestOrigin origin) {
        AttemptContext attempt = requireLiveProctor(actor, attemptId);
        requireRunning(attempt);
        Instant now = clock.instant();
        ProctorMessageDao.MessageRow row = toCandidate(actor, attempt, "WARN", text(body, MAX_MESSAGE), now);
        raiseWarningFlag(attempt, row.id(), now);
        record(actor, PROCTOR_WARNED, "ProctorMessage", row.id(), attempt, origin, Map.of());
        push.toCandidate(attempt.userId(), new LiveViews.CandidatePush("WARNED", attemptId, row.id(), row.body(), now));
        return view(row);
    }

    /** PRD LIV-5: a non-flagging message, typically the reply to a raised hand (which it closes). */
    @Transactional
    public LiveViews.Message message(CurrentUser actor, UUID attemptId, String body, RequestOrigin origin) {
        AttemptContext attempt = requireLiveProctor(actor, attemptId);
        requireRunning(attempt);
        Instant now = clock.instant();
        ProctorMessageDao.MessageRow row = toCandidate(actor, attempt, "MESSAGE", text(body, MAX_MESSAGE), now);
        messages.ackOpenHand(attemptId, now).ifPresent(hand -> push.toTopic(LiveDeltas.hands(attempt.examId()),
                new LiveViews.HandPush("CLEARED", hand, attemptId, null, now)));
        record(actor, PROCTOR_MESSAGED, "ProctorMessage", row.id(), attempt, origin, Map.of());
        push.toCandidate(attempt.userId(), new LiveViews.CandidatePush("MESSAGE", attemptId, row.id(), row.body(), now));
        return view(row);
    }

    /** PRD LIV-3 Add note: goes to the attempt's review case, which is opened if needed. */
    @Transactional
    public void note(CurrentUser actor, UUID attemptId, String body, RequestOrigin origin) {
        AttemptContext attempt = requireProctor(actor, attemptId);
        String note = text(body, 4_000);
        Instant now = clock.instant();
        ReviewCase reviewCase = risk.ensureCase(attemptId, attempt.examId(), now);
        reviews.insertNote(ids.next(), reviewCase.id(), actor.userId(),
                actor.role() == Role.PROCTOR ? "PROCTOR_NOTE" : "NOTE", note, now);
        reviewCase.touch(actor.userId(), now);
        record(actor, ReviewEvents.NOTE_ADDED, ReviewEvents.CASE, reviewCase.id(), attempt, origin, Map.of());
    }

    // ---- candidate ---------------------------------------------------------------------------------------

    /** PRD LIV-5: one open raised hand per attempt, shown to the assigned proctors. */
    @Transactional
    public LiveViews.Message raiseHand(CurrentUser student, UUID attemptId, String body, RequestOrigin origin) {
        AttemptContext attempt = requireOwnLiveAttempt(student, attemptId);
        requireRunning(attempt);
        Instant now = clock.instant();
        ProctorMessageDao.MessageRow row = new ProctorMessageDao.MessageRow(ids.next(), attemptId, attempt.examId(),
                student.userId(), "CANDIDATE_TO_PROCTOR", "RAISE_HAND", text(body, MAX_HAND), null, now);
        if (!messages.insert(row)) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, "Your hand is already raised", "RAISED");
        }
        record(student, HAND_RAISED, "ProctorMessage", row.id(), attempt, origin, Map.of());
        push.toTopic(LiveDeltas.hands(attempt.examId()), new LiveViews.HandPush("RAISED", row.id(), attemptId, row.body(), now));
        return view(row);
    }

    /** Warnings and messages not yet acknowledged, so a reloaded page shows them again. */
    @Transactional(readOnly = true)
    public List<LiveViews.Message> pending(CurrentUser student, UUID attemptId) {
        requireOwnAttempt(student, attemptId);
        return messages.unacknowledgedForCandidate(attemptId).stream().map(ProctorActionService::view).toList();
    }

    /** PRD LIV-3: the candidate acknowledges a warning or message; acknowledging a warning is audited. */
    @Transactional
    public LiveViews.Message acknowledge(CurrentUser student, UUID attemptId, UUID messageId, RequestOrigin origin) {
        AttemptContext attempt = requireOwnAttempt(student, attemptId);
        ProctorMessageDao.MessageRow row = messages.find(messageId)
                .filter(m -> m.attemptId().equals(attemptId) && m.direction().equals("PROCTOR_TO_CANDIDATE"))
                .orElseThrow(() -> ApiException.notFound("Message not found"));
        if (messages.ack(messageId, clock.instant()) && row.kind().equals("WARN")) {
            record(student, WARNING_ACKNOWLEDGED, "ProctorMessage", messageId, attempt, origin, Map.of());
        }
        return view(messages.find(messageId).orElseThrow());
    }

    // ---- hands -------------------------------------------------------------------------------------------

    /** Open raised hands of the candidates this user watches. */
    @Transactional(readOnly = true)
    public List<LiveViews.Message> hands(CurrentUser actor, UUID examId) {
        if (actor.role() != Role.ADMIN && !exams.isAssignedProctor(examId, actor.userId(), null)) {
            throw ApiException.notFound("Exam not found");
        }
        List<LiveViews.Message> result = new ArrayList<>();
        for (ProctorMessageDao.MessageRow row : messages.openHands(examId)) {
            boolean visible = actor.role() == Role.ADMIN || attempts.context(row.attemptId())
                    .map(a -> exams.isAssignedProctor(examId, actor.userId(), a.userId())).orElse(false);
            if (visible) {
                result.add(view(row));
            }
        }
        return result;
    }

    @Transactional
    public void dismissHand(CurrentUser actor, UUID messageId, RequestOrigin origin) {
        ProctorMessageDao.MessageRow row = messages.find(messageId).filter(m -> m.kind().equals("RAISE_HAND"))
                .orElseThrow(() -> ApiException.notFound("Raised hand not found"));
        AttemptContext attempt = requireProctor(actor, row.attemptId());
        Instant now = clock.instant();
        if (messages.ack(messageId, now)) {
            record(actor, HAND_DISMISSED, "ProctorMessage", messageId, attempt, origin, Map.of());
            push.toTopic(LiveDeltas.hands(attempt.examId()), new LiveViews.HandPush("CLEARED", messageId, row.attemptId(), null, now));
        }
    }

    // ---- evidence (LIV-7, EVD-1) -------------------------------------------------------------------------

    /** Presigned POST policies for the frames the proctor's browser grabs from the live feeds (AD-22). */
    public List<LiveViews.CaptureUpload> presignCapture(CurrentUser actor, UUID attemptId, List<String> feeds) {
        AttemptContext attempt = requireLiveProctor(actor, attemptId);
        Set<String> wanted = new LinkedHashSet<>(feeds == null ? List.of() : feeds);
        if (wanted.isEmpty() || !FEEDS.containsAll(wanted)) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "feeds must be webcam and/or screen");
        }
        rateLimiter.check(RateLimitPolicy.PRESIGN, "capture:" + attemptId);
        UUID captureId = ids.next();
        return wanted.stream().map(feed -> {
            String key = capturePrefix(attempt) + captureId + "-" + feed + ".jpg";
            PresignedPost post = storage.presignPost(storage.properties().evidenceBucket(), key, "image/jpeg",
                    MAX_CAPTURE_BYTES, UPLOAD_TTL);
            return new LiveViews.CaptureUpload(feed, post.url(), post.objectKey(), post.formFields(), post.expiresAt());
        }).toList();
    }

    /** Registers uploaded capture frames after checking each object exists, is a JPEG and is small enough. */
    @Transactional
    public List<LiveViews.Evidence> registerCapture(CurrentUser actor, UUID attemptId, List<String> keys,
                                                    RequestOrigin origin) {
        AttemptContext attempt = requireLiveProctor(actor, attemptId);
        if (keys == null || keys.isEmpty() || keys.size() > 2) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Register one or two capture keys");
        }
        Instant now = clock.instant();
        List<LiveViews.Evidence> registered = new ArrayList<>();
        for (String key : keys) {
            if (key == null || !key.startsWith(capturePrefix(attempt)) || feedOf(key).isEmpty()) {
                throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Not a capture key of this attempt");
            }
            Optional<EvidenceDao.EvidenceRow> existing = evidence.findByKey(key);
            if (existing.isPresent()) {
                registered.add(view(existing.get()));
                continue;
            }
            StoredObject stored = storage.head(storage.properties().evidenceBucket(), key)
                    .filter(o -> o.sizeBytes() > 0 && o.sizeBytes() <= MAX_CAPTURE_BYTES && "image/jpeg".equals(o.contentType()))
                    .orElseThrow(() -> ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                            "The capture did not arrive as a JPEG of at most 500 KB"));
            EvidenceDao.EvidenceRow row = new EvidenceDao.EvidenceRow(ids.next(), attemptId, attempt.examId(), null,
                    "MANUAL_CAPTURE", key, (int) stored.sizeBytes(), now);
            evidence.insert(row);
            record(actor, EVIDENCE_CAPTURED, "Evidence", row.id(), attempt, origin, Map.of("feed", feedOf(key).orElseThrow()));
            registered.add(view(row));
        }
        return registered;
    }

    /** Evidence of an attempt for its reviewers (ADMIN, exam owners, assigned proctors). */
    @Transactional(readOnly = true)
    public List<LiveViews.Evidence> evidence(CurrentUser actor, UUID attemptId) {
        requireReviewer(actor, attemptId);
        return evidence.forAttempt(attemptId).stream().map(ProctorActionService::view).toList();
    }

    /** PRD EVD-3: a 5-minute presigned GET on the public endpoint; every view is audited. */
    @Transactional
    public LiveViews.EvidenceUrl evidenceUrl(CurrentUser actor, UUID evidenceId, RequestOrigin origin) {
        EvidenceDao.EvidenceRow row = evidence.find(evidenceId).orElseThrow(() -> ApiException.notFound("Evidence not found"));
        AttemptContext attempt = requireReviewer(actor, row.attemptId());
        String url = storage.presignGet(storage.properties().evidenceBucket(), row.objectKey(), VIEW_TTL);
        record(actor, EVIDENCE_VIEWED, "Evidence", evidenceId, attempt, origin, Map.of());
        return new LiveViews.EvidenceUrl(evidenceId, url, clock.instant().plus(VIEW_TTL));
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private ProctorMessageDao.MessageRow toCandidate(CurrentUser actor, AttemptContext attempt, String kind, String body,
                                                     Instant now) {
        ProctorMessageDao.MessageRow row = new ProctorMessageDao.MessageRow(ids.next(), attempt.attemptId(),
                attempt.examId(), actor.userId(), "PROCTOR_TO_CANDIDATE", kind, body, null, now);
        messages.insert(row);
        return row;
    }

    /** Server flag through the usual path (flags + outbox → review indexer, live tiles and alerts). */
    private void raiseWarningFlag(AttemptContext attempt, UUID messageId, Instant now) {
        FlagCode code = FlagCode.PROCTOR_WARNING;
        UUID flagId = ids.next();
        Map<String, String> details = Map.of("messageId", messageId.toString());
        flags.insert(new RiskFlagDao.NewFlag(flagId, attempt.attemptId(), attempt.examId(), code.name(),
                code.severity().name(), code.weight(), FlagRaised.SOURCE_SERVER, null, null, null, now, 0, 1,
                json.writeValueAsString(details)));
        FlagRaised event = new FlagRaised(attempt.attemptId(), attempt.examId(), attempt.userId(), code.name(),
                FlagRaised.SOURCE_SERVER, now, null, 0, 1, details, flagId);
        outbox.append(Topics.TELEMETRY_FLAGGED, attempt.attemptId().toString(), "RiskFlag",
                new EventEnvelope<>(ids.next(), FlagRaised.TYPE, 1, now, attempt.attemptId(), null, event));
    }

    private void record(CurrentUser actor, String action, String targetType, UUID targetId, AttemptContext attempt,
                        RequestOrigin origin, Map<String, Object> details) {
        audit.record(new AuditEvent(actor.userId(), actor.role().name(), action, targetType, targetId,
                attempt.examId(), attempt.attemptId(), origin.ip(), null, details));
    }

    /** ADMIN, or a proctor assigned to this candidate; anyone else gets 404. */
    private AttemptContext requireProctor(CurrentUser actor, UUID attemptId) {
        AttemptContext attempt = attempts.context(attemptId).orElseThrow(() -> ApiException.notFound("Attempt not found"));
        boolean allowed = actor.role() == Role.ADMIN
                || (actor.role() == Role.PROCTOR && exams.isAssignedProctor(attempt.examId(), actor.userId(), attempt.userId()));
        if (!allowed) {
            throw ApiException.notFound("Attempt not found");
        }
        return attempt;
    }

    private AttemptContext requireLiveProctor(CurrentUser actor, UUID attemptId) {
        AttemptContext attempt = requireProctor(actor, attemptId);
        if (!attempt.capabilities().contains(LiveService.LIVE_CAPABILITY)) {
            throw ApiException.forbidden("This exam is not live-proctored");
        }
        return attempt;
    }

    private AttemptContext requireReviewer(CurrentUser actor, UUID attemptId) {
        AttemptContext attempt = attempts.context(attemptId).orElseThrow(() -> ApiException.notFound("Attempt not found"));
        boolean allowed = switch (actor.role()) {
            case ADMIN -> true;
            case EXAMINER -> exams.isOwner(attempt.examId(), actor.userId());
            case PROCTOR -> exams.isAssignedProctor(attempt.examId(), actor.userId(), attempt.userId());
            case STUDENT -> false;
        };
        if (!allowed) {
            throw ApiException.notFound("Attempt not found");
        }
        return attempt;
    }

    private AttemptContext requireOwnAttempt(CurrentUser student, UUID attemptId) {
        return attempts.context(attemptId).filter(a -> a.userId().equals(student.userId()))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
    }

    private AttemptContext requireOwnLiveAttempt(CurrentUser student, UUID attemptId) {
        AttemptContext attempt = requireOwnAttempt(student, attemptId);
        if (!attempt.capabilities().contains(LiveService.LIVE_CAPABILITY)) {
            throw ApiException.notFound("This exam is not live-proctored");
        }
        return attempt;
    }

    private static void requireRunning(AttemptContext attempt) {
        if (!attempt.running()) {
            throw ApiException.conflict(ErrorCodes.ATTEMPT_NOT_IN_PROGRESS, "The attempt is not running", attempt.state());
        }
    }

    private static String text(String body, int max) {
        String value = body == null ? "" : body.strip();
        if (value.isEmpty() || value.length() > max) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "The text must be 1-" + max + " characters");
        }
        return value;
    }

    private static String capturePrefix(AttemptContext attempt) {
        return "evidence/" + attempt.examId() + "/" + attempt.attemptId() + "/capture-";
    }

    private static Optional<String> feedOf(String key) {
        return key.endsWith("-webcam.jpg") ? Optional.of("webcam") : key.endsWith("-screen.jpg") ? Optional.of("screen") : Optional.empty();
    }

    private static LiveViews.Message view(ProctorMessageDao.MessageRow m) {
        return new LiveViews.Message(m.id(), m.attemptId(), m.kind(), m.direction(), m.body(), m.createdAt(), m.ackedAt());
    }

    private static LiveViews.Evidence view(EvidenceDao.EvidenceRow e) {
        String feed = e.kind().equals("MANUAL_CAPTURE") ? feedOf(e.objectKey()).orElse("capture") : e.kind().toLowerCase();
        return new LiveViews.Evidence(e.id(), e.attemptId(), e.kind(), feed, e.sizeBytes(), e.uploadedAt());
    }
}
