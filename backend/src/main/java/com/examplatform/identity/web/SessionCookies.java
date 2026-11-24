package com.examplatform.identity.web;

import com.examplatform.identity.application.SessionTokens;
import com.examplatform.shared.security.AuthCookies;
import com.examplatform.shared.security.JwtService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Writes the auth cookies (PRD AUTH-2, invariant 13): {@code HttpOnly; Secure; SameSite=Strict}. The refresh
 * cookie is scoped to {@code /api/auth} so it is only ever sent to the refresh and logout endpoints.
 */
@Component
class SessionCookies {

    static final String REFRESH_PATH = "/api/auth";

    private final Clock clock;

    SessionCookies(Clock clock) {
        this.clock = clock;
    }

    void write(HttpServletResponse response, SessionTokens tokens) {
        long refreshMillis = Duration.between(clock.instant(), tokens.refreshExpiresAt()).toMillis();
        Duration refreshTtl = Duration.ofSeconds(Math.max(0, (refreshMillis + 999) / 1000));
        response.addHeader(HttpHeaders.SET_COOKIE,
                cookie(AuthCookies.ACCESS_TOKEN, tokens.accessToken(), "/", JwtService.ACCESS_TOKEN_TTL).toString());
        response.addHeader(HttpHeaders.SET_COOKIE,
                cookie(AuthCookies.REFRESH_TOKEN, tokens.refreshToken(), REFRESH_PATH, refreshTtl).toString());
    }

    void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(AuthCookies.ACCESS_TOKEN, "", "/", Duration.ZERO).toString());
        response.addHeader(HttpHeaders.SET_COOKIE,
                cookie(AuthCookies.REFRESH_TOKEN, "", REFRESH_PATH, Duration.ZERO).toString());
    }

    static String refreshToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (AuthCookies.REFRESH_TOKEN.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static ResponseCookie cookie(String name, String value, String path, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path(path)
                .maxAge(maxAge)
                .build();
    }
}
