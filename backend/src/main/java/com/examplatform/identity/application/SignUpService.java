package com.examplatform.identity.application;

import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.domain.PasswordPolicy;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD AUTH-8: anyone may create an account, and it is always a candidate (STUDENT) that sees no exam until an admin
 * or examiner adds it to a cohort. The address is not verified (no mail delivery yet); a later Google sign-in with the
 * same address proves it and discards this password (see {@link User#linkGoogle}).
 */
@Service
public class SignUpService {

    private final UserRepository users;
    private final SessionIssuer sessions;
    private final PasswordEncoder passwordEncoder;
    private final RateLimiter rateLimiter;
    private final IdentityAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    SignUpService(UserRepository users, SessionIssuer sessions, PasswordEncoder passwordEncoder, RateLimiter rateLimiter,
                  IdentityAudit audit, UuidV7 ids, Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** Creates the candidate and signs them in. */
    @Transactional
    public AuthService.LoginSucceeded signUp(String fullName, String rawEmail, String password, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.LOGIN_IP, String.valueOf(origin.ip()));
        String email;
        try {
            email = User.normalizeEmail(rawEmail);
        } catch (IdentityRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Enter your email address");
        }
        PasswordPolicy.violation(password, email).ifPresent(message -> {
            throw ApiException.badRequest(ErrorCodes.WEAK_PASSWORD, message);
        });
        if (users.existsByEmail(email)) {
            throw emailTaken();
        }
        Instant now = clock.instant();
        User user;
        try {
            user = users.saveAndFlush(User.signUp(ids.next(), email, fullName, passwordEncoder.encode(password), now));
        } catch (IdentityRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Enter your full name");
        } catch (DataIntegrityViolationException e) {
            throw emailTaken(); // a concurrent sign-up with the same address won
        }
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.USER_SIGNED_UP, origin, Map.of("method", "PASSWORD"));
        SessionTokens tokens = sessions.start(user, origin, now);
        audit.bySubject(user.id(), user.role().name(), IdentityAudit.LOGIN_SUCCEEDED, origin, Map.of("method", "PASSWORD"));
        return new AuthService.LoginSucceeded(UserView.of(user), tokens);
    }

    private static ApiException emailTaken() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCodes.EMAIL_TAKEN,
                "An account with this email already exists. Sign in instead, or use your invite link.");
    }
}
