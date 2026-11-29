package com.examplatform.identity.web;

import com.examplatform.identity.application.GoogleOAuth;
import com.examplatform.identity.application.GoogleSignInService;
import com.examplatform.shared.ratelimit.RateLimitExceededException;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * PRD AUTH-9 browser round trip: {@code /start} remembers state, PKCE verifier, nonce and the page to return to in a
 * 10-minute HttpOnly cookie and redirects to Google; {@code /callback} checks the state (the flow's CSRF protection),
 * signs in and redirects into the app. Failures land on {@code /login?error=<code>}.
 *
 * <p>The pending cookie is {@code SameSite=Lax} because Google's redirect back is a cross-site navigation; the session
 * cookies it sets stay {@code Strict}, and the SPA's own requests after the redirect are same-site, so they carry them.
 */
@RestController
@RequestMapping("/api/auth/google")
class GoogleAuthController {

    private static final Logger log = LoggerFactory.getLogger(GoogleAuthController.class);
    static final String PENDING_COOKIE = "google_oauth";
    private static final String PATH = "/api/auth/google";
    private static final Duration PENDING_TTL = Duration.ofMinutes(10);

    private final GoogleOAuth google;
    private final GoogleSignInService signIns;
    private final SessionCookies cookies;

    GoogleAuthController(GoogleOAuth google, GoogleSignInService signIns, SessionCookies cookies) {
        this.google = google;
        this.signIns = signIns;
        this.cookies = cookies;
    }

    @GetMapping("/start")
    @PreAuthorize("permitAll()")
    ResponseEntity<Void> start(@RequestParam(required = false) String next) {
        if (!google.enabled()) {
            return redirect("/login?error=google_disabled");
        }
        GoogleOAuth.Pending pending = google.newPending();
        String value = String.join(".", pending.state(), pending.codeVerifier(), pending.nonce(),
                Base64.getUrlEncoder().withoutPadding().encodeToString(safeNext(next).getBytes(StandardCharsets.UTF_8)));
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.SET_COOKIE, pendingCookie(value, PENDING_TTL).toString())
                .location(google.authorizationUri(pending))
                .build();
    }

    @GetMapping("/callback")
    @PreAuthorize("permitAll()")
    ResponseEntity<Void> callback(@RequestParam(required = false) String code, @RequestParam(required = false) String state,
                                  @RequestParam(required = false) String error, HttpServletRequest http,
                                  HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, pendingCookie("", Duration.ZERO).toString());
        String[] parts = pendingValue(http);
        if (parts == null || state == null || !constantTimeEquals(parts[0], state)) {
            return redirect("/login?error=google_expired");
        }
        if (error != null || code == null) {
            return redirect("/login?error=google_cancelled");
        }
        String next = new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8);
        try {
            GoogleOAuth.GoogleIdentity identity = google.exchange(code, new GoogleOAuth.Pending(parts[0], parts[1], parts[2]));
            return switch (signIns.signIn(identity, RequestOrigin.of(http))) {
                case GoogleSignInService.SignedIn ok -> {
                    cookies.write(response, ok.tokens());
                    yield redirect(safeNext(next));
                }
                case GoogleSignInService.Refused refused -> redirect("/login?error=" + refused.code());
            };
        } catch (GoogleOAuth.GoogleSignInException e) {
            log.warn("Google sign-in failed: {} ({})", e.code(), e.getMessage());
            return redirect("/login?error=" + e.code());
        } catch (RateLimitExceededException e) {
            return redirect("/login?error=rate_limited");
        }
    }

    /** Only a path on this site, never the API or the sign-in page itself (no open redirect). */
    static String safeNext(String next) {
        if (next == null || !next.startsWith("/") || next.startsWith("//") || next.startsWith("/\\")
                || next.startsWith("/api") || next.startsWith("/login") || next.length() > 512) {
            return "/";
        }
        return next;
    }

    private static String[] pendingValue(HttpServletRequest http) {
        Cookie[] all = http.getCookies();
        if (all == null) {
            return null;
        }
        for (Cookie cookie : all) {
            if (PENDING_COOKIE.equals(cookie.getName())) {
                String[] parts = cookie.getValue().split("\\.");
                return parts.length == 4 ? parts : null;
            }
        }
        return null;
    }

    private static ResponseCookie pendingCookie(String value, Duration maxAge) {
        return ResponseCookie.from(PENDING_COOKIE, value).httpOnly(true).secure(true).sameSite("Lax").path(PATH)
                .maxAge(maxAge).build();
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }
}
