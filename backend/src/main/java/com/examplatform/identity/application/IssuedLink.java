package com.examplatform.identity.application;

import java.time.Instant;

/** A freshly issued invite / password-reset link; shown once to the admin and never stored in clear. */
public record IssuedLink(String url, Instant expiresAt) {

    @Override
    public String toString() {
        return "IssuedLink[expiresAt=" + expiresAt + ", url=redacted]";
    }
}
