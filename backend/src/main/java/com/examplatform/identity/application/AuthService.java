package com.examplatform.identity.application;

import com.examplatform.identity.domain.RefreshToken;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.web.RequestOrigin;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login, refresh rotation and logout (PRD AUTH-1, AUTH-2, AUTH-5; ARCHITECTURE §6.4).
 *
 * <p>Failures are returned, not thrown, so the failure bookkeeping (lockout counter, revocations, audit) commits.
 * Every failure looks the same to the caller: unknown account, wrong password, locked and inactive accounts all
 * yield {@code INVALID_CREDENTIALS}, and unknown accounts still pay for one password hash comparison.
 */
@Service
public class AuthService {

    public sealed interface LoginOutcome permits LoginSucceeded, LoginFailed {
    }

    public record LoginSucceeded(UserView user, SessionTokens tokens) implements LoginOutcome {
    }

    public record LoginFailed() implements LoginOutcome {
    }

    public sealed interface RefreshOutcome permits Refreshed, RefreshRejected {
    }

    public record Refreshed(SessionTokens tokens) implements RefreshOutcome {
    }

    public record RefreshRejected() implements RefreshOutcome {
    }

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final SessionIssuer sessions;
    private final PasswordEncoder passwordEncoder;
    private final RateLimiter rateLimiter;
    private final IdentityAudit audit;
    private final DeferredSessions deferredSessions;
    private final Clock clock;
    private final String dummyHash;

    AuthService(UserRepository users, RefreshTokenRepository refreshTokens, SessionIssuer sessions,
                PasswordEncoder passwordEncoder, RateLimiter rateLimiter, IdentityAudit audit,
                DeferredSessions deferredSessions, Clock clock) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.sessions = sessions;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.deferredSessions = deferredSessions;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode("timing-equalizer-" + System.identityHashCode(this));
    }

    @Transactional
    public LoginOutcome login(String rawEmail, String password, RequestOrigin origin) {
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        rateLimiter.check(RateLimitPolicy.LOGIN_EMAIL, email);
        Instant now = clock.instant();

        Optional<User> found = users.findByEmail(email);
        if (found.isEmpty()) {
            passwordEncoder.matches(password, dummyHash);
            audit.bySubject(null, null, IdentityAudit.LOGIN_FAILED, origin,
                    Map.of("reason", "UNKNOWN_ACCOUNT", "emailSha256", sha256(email)));
            return new LoginFailed();
        }
        User user = found.get();
        if (!user.canAttemptLogin(now)) {
            passwordEncoder.matches(password, dummyHash);
            String reason = user.isLocked(now) ? "LOCKED" : "NOT_ACTIVE_" + user.status();
            audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_FAILED, origin, Map.of("reason", reason));
            return new LoginFailed();
        }
        if (!passwordEncoder.matches(password, user.passwordHash())) {
            boolean locked = user.recordFailedLogin(now);
            audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_FAILED, origin,
                    Map.of("reason", "BAD_PASSWORD", "lockedNow", locked));
            return new LoginFailed();
        }
        user.recordSuccessfulLogin(now);
        SessionTokens tokens = sessions.start(user, origin, now);
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_SUCCEEDED, origin, Map.of());
        return new LoginSucceeded(UserView.of(user), tokens);
    }

    /**
     * Rotates the refresh token. Presenting a token that was already rotated is treated as theft: the whole
     * family is revoked and the reuse is audited (ARCHITECTURE §6.4.4).
     */
    @Transactional
    public RefreshOutcome refresh(String rawRefreshToken, RequestOrigin origin) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return new RefreshRejected();
        }
        Instant now = clock.instant();
        Optional<RefreshToken> found = refreshTokens.findByTokenHash(OpaqueTokens.hash(rawRefreshToken));
        if (found.isEmpty()) {
            return new RefreshRejected();
        }
        RefreshToken current = found.get();
        if (current.wasRotated()) {
            refreshTokens.revokeFamily(current.familyId(), now);
            audit.bySubject(current.userId(), null, IdentityAudit.REFRESH_TOKEN_REUSE, origin,
                    Map.of("familyId", current.familyId().toString()));
            return new RefreshRejected();
        }
        if (!current.isUsable(now)) { // revoked by logout/reset or expired: reject quietly
            return new RefreshRejected();
        }
        // Lockout only gates password attempts; it must not let an attacker end the owner's live session.
        // PRD AUTH-7: a user deactivated mid-attempt keeps refreshing until the attempt ends.
        Optional<User> user = users.findById(current.userId()).filter(deferredSessions::keepsSession);
        if (user.isEmpty()) {
            refreshTokens.revokeFamily(current.familyId(), now);
            return new RefreshRejected();
        }
        SessionIssuer.Issued next = sessions.rotate(user.get(), current, origin, now);
        if (refreshTokens.markRotated(current.id(), next.refreshToken().id(), now) != 1) {
            // A concurrent request rotated this token first; this request loses without punishing the session.
            refreshTokens.deleteById(next.refreshToken().id());
            return new RefreshRejected();
        }
        return new Refreshed(next.tokens());
    }

    /** Revokes the session's refresh family. Always succeeds from the caller's point of view. */
    @Transactional
    public void logout(String rawRefreshToken, RequestOrigin origin) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        refreshTokens.findByTokenHash(OpaqueTokens.hash(rawRefreshToken)).ifPresent(token -> {
            refreshTokens.revokeFamily(token.familyId(), clock.instant());
            audit.bySubject(token.userId(), null, IdentityAudit.LOGOUT, origin,
                    Map.of("familyId", token.familyId().toString()));
        });
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
