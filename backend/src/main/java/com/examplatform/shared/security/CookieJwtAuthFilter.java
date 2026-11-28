package com.examplatform.shared.security;

import com.examplatform.shared.web.ErrorCodes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request from the {@code access_token} cookie (ARCHITECTURE §6.4.2). Requests without a valid
 * token continue anonymously; protected endpoints then answer 401 with {@code TOKEN_EXPIRED} or
 * {@code UNAUTHENTICATED}, which tells the SPA whether to refresh. The authenticated user's ID goes into the
 * logging MDC as {@code userId} for the rest of the request (PRD NFR-11).
 */
class CookieJwtAuthFilter extends OncePerRequestFilter {

    static final String AUTH_ERROR_ATTRIBUTE = CookieJwtAuthFilter.class.getName() + ".error";
    static final String MDC_USER_ID = "userId";

    private final JwtService jwtService;
    private final List<AccessTokenRevocationCheck> revocationChecks;
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

    CookieJwtAuthFilter(JwtService jwtService, List<AccessTokenRevocationCheck> revocationChecks) {
        this.jwtService = jwtService;
        this.revocationChecks = List.copyOf(revocationChecks);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = accessToken(request);
        if (token != null) {
            switch (jwtService.verify(token)) {
                case JwtService.Valid valid -> authenticate(request, valid);
                case JwtService.Expired expired -> request.setAttribute(AUTH_ERROR_ATTRIBUTE, ErrorCodes.TOKEN_EXPIRED);
                case JwtService.Invalid invalid -> request.setAttribute(AUTH_ERROR_ATTRIBUTE, ErrorCodes.UNAUTHENTICATED);
            }
        }
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_USER_ID);
        }
    }

    private void authenticate(HttpServletRequest request, JwtService.Valid valid) {
        CurrentUser user = valid.user();
        for (AccessTokenRevocationCheck check : revocationChecks) {
            if (check.isRevoked(user, valid.issuedAt())) {
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, ErrorCodes.UNAUTHENTICATED);
                return;
            }
        }
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(new SimpleGrantedAuthority(user.role().authority())));
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolder.setContext(context);
        MDC.put(MDC_USER_ID, user.userId().toString());
    }

    private static String accessToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (AuthCookies.ACCESS_TOKEN.equals(cookie.getName()) && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
