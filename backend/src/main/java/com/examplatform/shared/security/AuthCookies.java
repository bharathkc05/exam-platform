package com.examplatform.shared.security;

/** Cookie names of the cookie-only auth scheme (PRD AUTH-2/3, ARCHITECTURE §6.4). */
public final class AuthCookies {

    /** JWT access token, {@code HttpOnly; Secure; SameSite=Strict}, path {@code /}. */
    public static final String ACCESS_TOKEN = "access_token";

    /** Opaque refresh token, {@code HttpOnly; Secure; SameSite=Strict}, path {@code /api/auth}. */
    public static final String REFRESH_TOKEN = "refresh_token";

    /** JS-readable double-submit CSRF cookie; its value is echoed in {@link #CSRF_HEADER}. */
    public static final String CSRF_COOKIE = "XSRF-TOKEN";

    public static final String CSRF_HEADER = "X-CSRF-Token";

    private AuthCookies() {
    }
}
