package com.examplatform.identity.application;

import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.attempts.RunningAttempts;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.attempt.AttemptLifecycleEvent;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD AUTH-7: a candidate deactivated mid-attempt continues until the attempt ends (no silent loss), and the exam
 * owner is told. Deactivation then blocks new logins at once, the existing session (including refresh) stays usable
 * while an attempt runs, an ACCOUNT_DEACTIVATED flag goes to the attempt's review timeline, and the sessions are
 * revoked when the last running attempt ends ({@code identity-session-revoker}).
 */
@Service
public class DeferredSessions {

    static final String GROUP = "identity-session-revoker";
    static final String FLAG_ACCOUNT_DEACTIVATED = "ACCOUNT_DEACTIVATED";

    private final ObjectProvider<RunningAttempts> runningAttempts;
    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final TokensValidAfterCheck tokensValidAfter;
    private final ProcessedEventGuard guard;
    private final OutboxWriter outbox;
    private final IdentityAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    DeferredSessions(ObjectProvider<RunningAttempts> runningAttempts, UserRepository users,
                     RefreshTokenRepository refreshTokens, TokensValidAfterCheck tokensValidAfter,
                     ProcessedEventGuard guard, OutboxWriter outbox, IdentityAudit audit, UuidV7 ids, Clock clock) {
        this.runningAttempts = runningAttempts;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.tokensValidAfter = tokensValidAfter;
        this.guard = guard;
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** Running attempts of the user; none when no module provides them (e.g. identity booted alone). */
    List<RunningAttempts.RunningAttempt> running(UUID userId) {
        RunningAttempts provider = runningAttempts.getIfAvailable();
        return provider == null ? List.of() : provider.forUser(userId);
    }

    /** Whether a deactivated user's session may still refresh: only while an attempt runs. */
    boolean keepsSession(User user) {
        return user.status() == UserStatus.ACTIVE
                || (user.status() == UserStatus.DEACTIVATED && !running(user.id()).isEmpty());
    }

    /** Flags the deactivation on each running attempt so the exam owner sees it (FLG-1, source SERVER). */
    @Transactional(propagation = Propagation.MANDATORY)
    void flagDeactivation(UUID userId, List<RunningAttempts.RunningAttempt> attempts) {
        Instant now = clock.instant();
        for (RunningAttempts.RunningAttempt attempt : attempts) {
            FlagRaised flag = FlagRaised.server(attempt.attemptId(), attempt.examId(), userId,
                    FLAG_ACCOUNT_DEACTIVATED, now, Map.of());
            outbox.append(Topics.TELEMETRY_FLAGGED, attempt.attemptId().toString(), "User",
                    new EventEnvelope<>(ids.next(), FlagRaised.TYPE, 1, now, attempt.attemptId(), null, flag));
        }
    }

    /** {@code identity-session-revoker}: after an attempt ended, revoke a deactivated user's deferred sessions. */
    @Transactional
    public void onAttemptEvent(EventEnvelope<AttemptLifecycleEvent> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId()) || !envelope.payload().kind().endsAttempt()) {
            return;
        }
        UUID userId = envelope.payload().userId();
        users.findById(userId)
                .filter(user -> user.status() == UserStatus.DEACTIVATED)
                .filter(user -> running(userId).isEmpty())
                .ifPresent(user -> {
                    Instant now = clock.instant();
                    user.endDeferredSessions(now);
                    refreshTokens.revokeAllForUser(userId, now);
                    tokensValidAfter.evictAfterCommit(userId);
                    audit.bySystem(IdentityAudit.USER_SESSIONS_REVOKED, IdentityAudit.USER, userId,
                            Map.of("cause", "ATTEMPT_ENDED", "attemptId", envelope.payload().attemptId().toString()));
                });
    }
}
