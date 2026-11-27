package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserProfile;
import com.examplatform.proctoring.persistence.EvidenceDao;
import com.examplatform.proctoring.persistence.ProctorMessageDao;
import com.examplatform.proctoring.persistence.RetentionDao;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.privacy.PrivacyRequestEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import com.examplatform.shared.storage.ObjectStorage;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code proctoring-erasure} (PRD PRV-3, AD-23): the cross-module half of a DPDP request. Proctoring can read delivery
 * and identity, so it decides deferral, erases evidence and assembles the export, then reports DEFERRED or COMPLETED to
 * identity on the same topic. Identity anonymizes the profile when the erasure completes.
 */
@Service
public class PrivacyWorker {

    static final String GROUP = "proctoring-erasure";
    static final String DEFER_RESULT = "A result of yours has not been released yet. Your data is erased once it is.";
    static final String DEFER_REVIEW = "A review of one of your attempts is still open. Your data is erased once it is resolved.";

    /** The export file (PRD PRV-3: profile, attempts, scores, flags, evidence list). No answers, no image URLs. */
    record Export(Instant generatedAt, Optional<UserProfile> profile, List<AttemptExport> attempts) {
    }

    record AttemptExport(String examTitle, String state, Instant startedAt, Instant submittedAt, String result,
                         BigDecimal total, BigDecimal max, List<FlagExport> flags, List<EvidenceExport> evidence,
                         List<MessageExport> messages) {
    }

    record FlagExport(String code, String severity, String source, Instant at, int occurrences, boolean dismissed) {
    }

    record EvidenceExport(String kind, Instant uploadedAt, boolean purged) {
    }

    record MessageExport(String kind, String direction, String body, Instant at) {
    }

    private final ProcessedEventGuard guard;
    private final AttemptQueryFacade attempts;
    private final IdentityFacade identity;
    private final RetentionDao retention;
    private final RetentionService purge;
    private final RiskFlagDao flags;
    private final EvidenceDao evidence;
    private final ProctorMessageDao messages;
    private final ObjectStorage storage;
    private final OutboxWriter outbox;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;

    PrivacyWorker(ProcessedEventGuard guard, AttemptQueryFacade attempts, IdentityFacade identity, RetentionDao retention,
                  RetentionService purge, RiskFlagDao flags, EvidenceDao evidence, ProctorMessageDao messages,
                  ObjectStorage storage, OutboxWriter outbox, UuidV7 ids, JsonMapper json, Clock clock) {
        this.guard = guard;
        this.attempts = attempts;
        this.identity = identity;
        this.retention = retention;
        this.purge = purge;
        this.flags = flags;
        this.evidence = evidence;
        this.messages = messages;
        this.storage = storage;
        this.outbox = outbox;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void onRequest(EventEnvelope<PrivacyRequestEvent> envelope) {
        PrivacyRequestEvent event = envelope.payload();
        if (event.stage() != PrivacyRequestEvent.Stage.REQUESTED || !guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        List<AttemptQueryFacade.UserAttempt> mine = attempts.attemptsOf(event.userId());
        switch (event.kind()) {
            case EXPORT -> report(event, PrivacyRequestEvent.Stage.COMPLETED, null, export(event, mine));
            case ERASURE -> erase(event, mine);
        }
    }

    private void erase(PrivacyRequestEvent event, List<AttemptQueryFacade.UserAttempt> mine) {
        if (mine.stream().anyMatch(a -> !a.settled())) {
            report(event, PrivacyRequestEvent.Stage.DEFERRED, DEFER_RESULT, null);
            return;
        }
        List<java.util.UUID> attemptIds = mine.stream().map(AttemptQueryFacade.UserAttempt::attemptId).toList();
        Set<java.util.UUID> open = retention.withOpenCase(attemptIds);
        if (!open.isEmpty()) {
            report(event, PrivacyRequestEvent.Stage.DEFERRED, DEFER_REVIEW, null);
            return;
        }
        Instant now = clock.instant();
        for (AttemptQueryFacade.UserAttempt a : mine) {
            purge.purgeAttempt(a.examId(), a.attemptId(), "ERASURE", now);
        }
        retention.redactCandidateMessages(attemptIds);
        report(event, PrivacyRequestEvent.Stage.COMPLETED, null, null);
    }

    private String export(PrivacyRequestEvent event, List<AttemptQueryFacade.UserAttempt> mine) {
        List<AttemptExport> items = mine.stream().map(a -> new AttemptExport(a.examTitle(), a.state(), a.startedAt(),
                a.submittedAt(), a.result(), a.total(), a.max(),
                flags.forAttempt(a.attemptId()).stream().map(f -> new FlagExport(f.code(), f.severity(), f.source(),
                        f.receivedAt(), f.occurrences(), f.dismissed())).toList(),
                evidenceOf(a),
                messages.forAttempt(a.attemptId()).stream().map(m -> new MessageExport(m.kind(), m.direction(), m.body(),
                        m.createdAt())).toList())).toList();
        Export export = new Export(clock.instant(), identity.profile(event.userId()), items);
        String key = "privacy-exports/" + event.userId() + "/" + event.requestId() + ".json";
        storage.put(storage.properties().reportsBucket(), key, json.writeValueAsBytes(export), "application/json");
        return key;
    }

    private List<EvidenceExport> evidenceOf(AttemptQueryFacade.UserAttempt a) {
        return evidence.forAttemptIncludingPurged(a.attemptId()).stream()
                .map(e -> new EvidenceExport(e.kind(), e.uploadedAt(), e.purged())).toList();
    }

    private void report(PrivacyRequestEvent request, PrivacyRequestEvent.Stage stage, String reason, String exportKey) {
        Instant now = clock.instant();
        PrivacyRequestEvent event = new PrivacyRequestEvent(request.requestId(), request.userId(), request.kind(), stage,
                reason, exportKey, now);
        outbox.append(Topics.PRIVACY_ERASURE, request.userId().toString(), "PrivacyRequest",
                new EventEnvelope<>(ids.next(), PrivacyRequestEvent.TYPE, 1, now, request.requestId(), null, event));
    }
}
