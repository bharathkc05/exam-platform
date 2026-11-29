package com.examplatform.identity.application;

import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD AUTH-9: signs in with a verified Google identity. The Google account is found by its stable subject, then by
 * email; an unknown address becomes a new candidate (AUTH-8). Deactivated and erased accounts stay locked out, and an
 * account already linked to a different Google account is never taken over.
 */
@Service
public class GoogleSignInService {

    public sealed interface Outcome permits SignedIn, Refused {
    }

    public record SignedIn(UserView user, SessionTokens tokens, boolean created) implements Outcome {
    }

    /** {@code code} is shown on the sign-in page ({@code /login?error=...}). */
    public record Refused(String code) implements Outcome {
    }

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final TokensValidAfterCheck tokensValidAfter;
    private final SessionIssuer sessions;
    private final RateLimiter rateLimiter;
    private final IdentityAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    GoogleSignInService(UserRepository users, RefreshTokenRepository refreshTokens,
                        TokensValidAfterCheck tokensValidAfter, SessionIssuer sessions, RateLimiter rateLimiter,
                        IdentityAudit audit, UuidV7 ids, Clock clock) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.tokensValidAfter = tokensValidAfter;
        this.sessions = sessions;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public Outcome signIn(GoogleOAuth.GoogleIdentity identity, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        Instant now = clock.instant();
        String email = User.normalizeEmail(identity.email());
        Optional<User> bySubject = users.findByGoogleSubject(identity.subject());
        User user;
        boolean created = false;
        if (bySubject.isPresent()) {
            user = bySubject.get();
        } else {
            Optional<User> byEmail = users.findByEmail(email);
            if (byEmail.isPresent()) {
                user = byEmail.get();
                try {
                    boolean discarded = user.linkGoogle(identity.subject(), now);
                    if (discarded) {
                        refreshTokens.revokeAllForUser(user.id(), now);
                        tokensValidAfter.evictAfterCommit(user.id());
                    }
                    audit.bySubject(user.id(), user.role().name(), IdentityAudit.GOOGLE_LINKED, origin,
                            Map.of("unverifiedPasswordDiscarded", discarded));
                } catch (IdentityRuleViolation e) {
                    audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_FAILED, origin,
                            Map.of("reason", "GOOGLE_LINK_REFUSED_" + user.status(), "method", "GOOGLE"));
                    return new Refused(user.googleSubject() != null ? "google_other_account" : "account_disabled");
                }
            } else {
                user = users.saveAndFlush(User.fromGoogle(ids.next(), email, displayName(identity, email),
                        identity.subject(), now));
                created = true;
                audit.bySubject(user.id(), user.role().name(), IdentityAudit.USER_SIGNED_UP, origin, Map.of("method", "GOOGLE"));
            }
        }
        if (!user.canSignInWithGoogle()) {
            audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_FAILED, origin,
                    Map.of("reason", "NOT_ACTIVE_" + user.status(), "method", "GOOGLE"));
            return new Refused("account_disabled");
        }
        SessionTokens tokens = sessions.start(user, origin, now);
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_SUCCEEDED, origin, Map.of("method", "GOOGLE"));
        return new SignedIn(UserView.of(user), tokens, created);
    }

    private static String displayName(GoogleOAuth.GoogleIdentity identity, String email) {
        String name = identity.name() == null ? "" : identity.name().trim();
        if (!name.isEmpty()) {
            return name.length() > 200 ? name.substring(0, 200) : name;
        }
        return email.substring(0, email.indexOf('@'));
    }
}
