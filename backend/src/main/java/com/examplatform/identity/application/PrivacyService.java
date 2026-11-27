package com.examplatform.identity.application;

import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.identity.persistence.PrivacyRequestDao;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.privacy.PrivacyRequestEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.storage.ObjectStorage;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DPDP data-principal requests (PRD PRV-3, AD-23). Identity records the request and its 30-day SLA and publishes
 * REQUESTED; proctoring decides deferral (open review case, unreleased result), erases evidence or writes the export,
 * and reports back. On a completed erasure identity anonymizes the profile in the same transaction. Requests and
 * outcomes are audited.
 */
@Service
public class PrivacyService {

    static final String GROUP = "identity-erasure-tracker";
    static final Duration SLA = Duration.ofDays(30);
    static final Duration DOWNLOAD_TTL = Duration.ofMinutes(5);
    static final String PRIVACY_REQUESTED = "PRIVACY_REQUESTED";
    static final String PRIVACY_DEFERRED = "PRIVACY_DEFERRED";
    static final String PRIVACY_COMPLETED = "PRIVACY_COMPLETED";
    static final String PRIVACY_EXPORT_DOWNLOADED = "PRIVACY_EXPORT_DOWNLOADED";
    static final String PRIVACY_REQUEST = "PrivacyRequest";

    /** @param overdue open and past its due date (PRD PRV-3 SLA indicator) */
    public record RequestView(UUID id, UUID userId, String userName, String kind, String status, String deferralReason,
                              boolean exportReady, Instant requestedAt, Instant dueAt, Instant completedAt,
                              boolean overdue) {
    }

    public record Download(String url, Instant expiresAt) {
    }

    private final PrivacyRequestDao requests;
    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final TokensValidAfterCheck tokensValidAfter;
    private final IdentityQueries queries;
    private final ObjectStorage storage;
    private final OutboxWriter outbox;
    private final ProcessedEventGuard guard;
    private final IdentityAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    PrivacyService(PrivacyRequestDao requests, UserRepository users, RefreshTokenRepository refreshTokens,
                   TokensValidAfterCheck tokensValidAfter, IdentityQueries queries, ObjectStorage storage,
                   OutboxWriter outbox, ProcessedEventGuard guard, IdentityAudit audit, UuidV7 ids, Clock clock) {
        this.requests = requests;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.tokensValidAfter = tokensValidAfter;
        this.queries = queries;
        this.storage = storage;
        this.outbox = outbox;
        this.guard = guard;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** PRD PRV-3: one open request per kind; erasure is irreversible once completed. */
    @Transactional
    public RequestView request(CurrentUser student, PrivacyRequestEvent.Kind kind, RequestOrigin origin) {
        Instant now = clock.instant();
        UUID id = ids.next();
        if (!requests.insert(id, student.userId(), kind.name(), now, now.plus(SLA))) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION,
                    "You already have an open " + kind.name().toLowerCase() + " request", "OPEN");
        }
        publish(id, student.userId(), kind, now);
        audit.byUser(student, PRIVACY_REQUESTED, PRIVACY_REQUEST, id, origin, Map.of("kind", kind.name()));
        return view(requests.find(id).orElseThrow(), Map.of());
    }

    @Transactional(readOnly = true)
    public List<RequestView> mine(CurrentUser student) {
        return requests.forUser(student.userId()).stream().map(r -> view(r, Map.of())).toList();
    }

    /** PRD PRV-3: the admin SLA view. */
    @Transactional(readOnly = true)
    public List<RequestView> all() {
        List<PrivacyRequestDao.RequestRow> rows = requests.adminList();
        Set<UUID> userIds = rows.stream().map(PrivacyRequestDao.RequestRow::userId).collect(Collectors.toSet());
        Map<UUID, String> names = userIds.isEmpty() ? Map.of() : queries.usersByIds(userIds).stream()
                .collect(Collectors.toMap(IdentityQueries.UserRow::id, IdentityQueries.UserRow::fullName));
        return rows.stream().map(r -> view(r, names)).toList();
    }

    /** A 5-minute link to the user's own export; audited. */
    @Transactional
    public Download download(CurrentUser student, UUID requestId, RequestOrigin origin) {
        PrivacyRequestDao.RequestRow row = requests.find(requestId)
                .filter(r -> r.userId().equals(student.userId()) && r.exportObjectKey() != null)
                .orElseThrow(() -> ApiException.notFound("Export not found"));
        String url = storage.presignGet(storage.properties().reportsBucket(), row.exportObjectKey(), DOWNLOAD_TTL);
        audit.byUser(student, PRIVACY_EXPORT_DOWNLOADED, PRIVACY_REQUEST, requestId, origin, Map.of());
        return new Download(url, clock.instant().plus(DOWNLOAD_TTL));
    }

    /** {@code identity-erasure-tracker}: proctoring's DEFERRED or COMPLETED report. */
    @Transactional
    public void onEvent(EventEnvelope<PrivacyRequestEvent> envelope) {
        PrivacyRequestEvent event = envelope.payload();
        if (event.stage() == PrivacyRequestEvent.Stage.REQUESTED || !guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        Map<String, Object> details = Map.of("kind", event.kind().name());
        if (event.stage() == PrivacyRequestEvent.Stage.DEFERRED) {
            if (requests.defer(event.requestId(), event.reason())) {
                audit.bySystem(PRIVACY_DEFERRED, PRIVACY_REQUEST, event.requestId(), details);
            }
            return;
        }
        Instant now = clock.instant();
        if (!requests.complete(event.requestId(), event.exportKey(), now)) {
            return;
        }
        if (event.kind() == PrivacyRequestEvent.Kind.ERASURE) {
            users.findById(event.userId()).filter(u -> u.status() != UserStatus.ANONYMIZED).ifPresent(user -> anonymize(user, now));
        }
        audit.bySystem(PRIVACY_COMPLETED, PRIVACY_REQUEST, event.requestId(), details);
    }

    /** Re-asks proctoring about deferred requests (hourly): a case may have resolved or results been released. */
    @Transactional
    public int retryDeferred() {
        Instant now = clock.instant();
        int retried = 0;
        for (PrivacyRequestDao.RequestRow row : requests.deferred()) {
            if (requests.retry(row.id())) {
                publish(row.id(), row.userId(), PrivacyRequestEvent.Kind.valueOf(row.kind()), now);
                retried++;
            }
        }
        return retried;
    }

    private void anonymize(User user, Instant now) {
        user.anonymize(now);
        refreshTokens.revokeAllForUser(user.id(), now);
        tokensValidAfter.evictAfterCommit(user.id());
        audit.bySystem(IdentityAudit.USER_ANONYMIZED, IdentityAudit.USER, user.id(), Map.of());
    }

    private void publish(UUID requestId, UUID userId, PrivacyRequestEvent.Kind kind, Instant now) {
        PrivacyRequestEvent event = new PrivacyRequestEvent(requestId, userId, kind, PrivacyRequestEvent.Stage.REQUESTED,
                null, null, now);
        outbox.append(Topics.PRIVACY_ERASURE, userId.toString(), PRIVACY_REQUEST,
                new EventEnvelope<>(ids.next(), PrivacyRequestEvent.TYPE, 1, now, requestId, null, event));
    }

    private RequestView view(PrivacyRequestDao.RequestRow r, Map<UUID, String> names) {
        boolean open = !r.status().equals("COMPLETED") && !r.status().equals("REJECTED");
        return new RequestView(r.id(), r.userId(), names.get(r.userId()), r.kind(), r.status(), r.deferralReason(),
                r.exportObjectKey() != null, r.requestedAt(), r.dueAt(), r.completedAt(),
                open && clock.instant().isAfter(r.dueAt()));
    }
}
