package com.examplatform.identity.application;

import com.examplatform.identity.domain.ActionToken;
import com.examplatform.identity.persistence.ActionTokenRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.WebSecurityProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Issues single-use invite / password-reset links (PRD USR-2, AUTH-1). The token travels in the URL fragment,
 * which browsers never send to servers or in Referer headers, so it stays out of proxy and access logs.
 */
@Component
class ActionLinks {

    private final ActionTokenRepository tokens;
    private final OpaqueTokens opaqueTokens;
    private final UuidV7 ids;
    private final String publicOrigin;

    ActionLinks(ActionTokenRepository tokens, OpaqueTokens opaqueTokens, UuidV7 ids, WebSecurityProperties web) {
        this.tokens = tokens;
        this.opaqueTokens = opaqueTokens;
        this.ids = ids;
        this.publicOrigin = web.publicOrigin().endsWith("/")
                ? web.publicOrigin().substring(0, web.publicOrigin().length() - 1)
                : web.publicOrigin();
    }

    /**
     * Supersedes any open token of the same purpose, then issues a new one. Requires a transaction. The
     * supersede query flushes and clears the persistence context, so call it after mutating loaded aggregates.
     */
    IssuedLink issue(UUID userId, ActionToken.Purpose purpose, Instant now) {
        tokens.supersede(userId, purpose, now);
        return issueFresh(userId, purpose, now);
    }

    /** For a user created in this transaction: nothing can be open yet, so nothing is superseded. */
    IssuedLink issueForNewUser(UUID userId, Instant now) {
        return issueFresh(userId, ActionToken.Purpose.INVITE, now);
    }

    private IssuedLink issueFresh(UUID userId, ActionToken.Purpose purpose, Instant now) {
        OpaqueTokens.Issued issued = opaqueTokens.issue();
        ActionToken token = tokens.save(new ActionToken(ids.next(), userId, purpose, issued.hash(), now));
        String path = switch (purpose) {
            case INVITE -> "/invite";
            case PASSWORD_RESET -> "/reset-password";
        };
        return new IssuedLink(publicOrigin + path + "#token=" + issued.raw(), token.expiresAt());
    }
}
