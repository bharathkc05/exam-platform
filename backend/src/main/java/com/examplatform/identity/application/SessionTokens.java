package com.examplatform.identity.application;

import java.time.Instant;

/**
 * Credentials of one login session handed to the web layer to set as cookies. Never logged.
 *
 * @param accessToken      ES256 JWT, 15 min
 * @param refreshToken     opaque rotating token, 8 h
 * @param refreshExpiresAt when the refresh cookie should expire
 */
public record SessionTokens(String accessToken, String refreshToken, Instant refreshExpiresAt) {

    @Override
    public String toString() {
        return "SessionTokens[redacted]";
    }
}
