package com.examplatform.shared.security;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * The authenticated caller, built from a verified access token. Controllers receive it with
 * {@code @AuthenticationPrincipal CurrentUser}. {@link #getName()} is the userId, which also keys STOMP user
 * destinations.
 *
 * @param sessionId      the {@code sid} claim; stable across token refreshes of one login session
 * @param tokenExpiresAt expiry of the access token that authenticated this request or WebSocket session
 */
public record CurrentUser(UUID userId, Role role, String sessionId, Instant tokenExpiresAt)
        implements AuthenticatedPrincipal {

    public CurrentUser {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(tokenExpiresAt, "tokenExpiresAt");
    }

    @Override
    public String getName() {
        return userId.toString();
    }

    public boolean hasRole(Role required) {
        return role == required;
    }
}
