package com.examplatform.identity.application;

import com.examplatform.identity.domain.ActionToken;
import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.domain.PasswordPolicy;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.ActionTokenRepository;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Self-service account actions behind single-use action tokens (PRD AUTH-1, USR-2): invite acceptance and
 * password reset. Reset links are issued in-app by an admin; a candidate's reset request is audited so the
 * admin can act on it. Mail delivery is optional per USR-2 and not configured.
 */
@Service
public class AccountService {

    private final UserRepository users;
    private final ActionTokenRepository actionTokens;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final TokensValidAfterCheck tokensValidAfter;
    private final RateLimiter rateLimiter;
    private final IdentityAudit audit;
    private final Clock clock;

    AccountService(UserRepository users, ActionTokenRepository actionTokens, RefreshTokenRepository refreshTokens,
                   PasswordEncoder passwordEncoder, TokensValidAfterCheck tokensValidAfter, RateLimiter rateLimiter,
                   IdentityAudit audit, Clock clock) {
        this.users = users;
        this.actionTokens = actionTokens;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.tokensValidAfter = tokensValidAfter;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.clock = clock;
    }

    /** PRD USR-2: sets the first password and activates the account. */
    @Transactional
    public void acceptInvite(String rawToken, String password, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        Instant now = clock.instant();
        ActionToken token = findToken(rawToken);
        User user = users.findById(token.userId()).orElseThrow(AccountService::invalidToken);
        requireStrong(password, user.email());
        consume(token, ActionToken.Purpose.INVITE, now);
        try {
            user.acceptInvite(passwordEncoder.encode(password), now);
        } catch (IdentityRuleViolation e) {
            throw invalidToken();
        }
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.INVITE_ACCEPTED, origin, Map.of());
    }

    /** PRD AUTH-1: replaces the password and ends every session of the account. */
    @Transactional
    public void resetPassword(String rawToken, String password, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        Instant now = clock.instant();
        ActionToken token = findToken(rawToken);
        User user = users.findById(token.userId()).orElseThrow(AccountService::invalidToken);
        requireStrong(password, user.email());
        consume(token, ActionToken.Purpose.PASSWORD_RESET, now);
        try {
            user.resetPassword(passwordEncoder.encode(password), now);
        } catch (IdentityRuleViolation e) {
            throw invalidToken();
        }
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.PASSWORD_RESET, origin, Map.of());
        refreshTokens.revokeAllForUser(user.id(), now);
        tokensValidAfter.evictAfterCommit(user.id());
    }

    /**
     * Records a forgotten-password request for an admin to act on. The response never reveals whether the
     * address belongs to an account.
     */
    @Transactional
    public void requestPasswordReset(String rawEmail, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        users.findByEmail(email)
                .filter(user -> user.status() == UserStatus.ACTIVE)
                .ifPresent(user -> audit.bySubject(user.id(), user.role().name(),
                        IdentityAudit.PASSWORD_RESET_REQUESTED, origin, Map.of()));
    }

    private ActionToken findToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw invalidToken();
        }
        return actionTokens.findByTokenHash(OpaqueTokens.hash(rawToken)).orElseThrow(AccountService::invalidToken);
    }

    private static void consume(ActionToken token, ActionToken.Purpose purpose, Instant now) {
        try {
            token.consume(purpose, now);
        } catch (IdentityRuleViolation e) {
            throw invalidToken();
        }
    }

    private static void requireStrong(String password, String email) {
        PasswordPolicy.violation(password, email).ifPresent(message -> {
            throw ApiException.badRequest(ErrorCodes.WEAK_PASSWORD, message);
        });
    }

    private static ApiException invalidToken() {
        return ApiException.badRequest(ErrorCodes.ACTION_TOKEN_INVALID, "This link is invalid, expired or already used");
    }
}
