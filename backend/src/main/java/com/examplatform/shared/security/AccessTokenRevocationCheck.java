package com.examplatform.shared.security;

import java.time.Instant;

/**
 * Extension point consulted for every validly signed access token. The identity module implements it with the
 * {@code tokensValidAfter} rule (ARCHITECTURE §6.4.2) so that deactivation and logout revoke access tokens
 * before they expire (PRD AUTH-7).
 */
public interface AccessTokenRevocationCheck {

    /** @return {@code true} if a token issued at {@code issuedAt} for {@code user} must be rejected */
    boolean isRevoked(CurrentUser user, Instant issuedAt);
}
