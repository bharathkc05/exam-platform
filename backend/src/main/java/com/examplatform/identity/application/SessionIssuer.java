package com.examplatform.identity.application;

import com.examplatform.identity.domain.RefreshToken;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.JwtService;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Starts and rotates login sessions (PRD AUTH-2). A session is a refresh-token family; its id is the {@code sid}
 * claim of every access token issued for it, which the attempt session lock later keys on (AUTH-6).
 */
@Component
class SessionIssuer {

    private final RefreshTokenRepository refreshTokens;
    private final OpaqueTokens opaqueTokens;
    private final JwtService jwt;
    private final UuidV7 ids;

    SessionIssuer(RefreshTokenRepository refreshTokens, OpaqueTokens opaqueTokens, JwtService jwt, UuidV7 ids) {
        this.refreshTokens = refreshTokens;
        this.opaqueTokens = opaqueTokens;
        this.jwt = jwt;
        this.ids = ids;
    }

    SessionTokens start(User user, RequestOrigin origin, Instant now) {
        return issue(user, ids.next(), origin, now).tokens();
    }

    /** Issues the successor of {@code current} in the same family. Returns the new token row and credentials. */
    Issued rotate(User user, RefreshToken current, RequestOrigin origin, Instant now) {
        return issue(user, current.familyId(), origin, now);
    }

    record Issued(RefreshToken refreshToken, SessionTokens tokens) {
    }

    private Issued issue(User user, UUID familyId, RequestOrigin origin, Instant now) {
        OpaqueTokens.Issued raw = opaqueTokens.issue();
        RefreshToken token = refreshTokens.save(new RefreshToken(
                ids.next(), user.id(), familyId, raw.hash(), now, origin.ip(), origin.userAgent()));
        String access = jwt.issue(user.id(), user.role(), familyId.toString());
        return new Issued(token, new SessionTokens(access, raw.raw(), token.expiresAt()));
    }
}
