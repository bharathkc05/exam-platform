package com.examplatform.shared.security;

import com.examplatform.shared.web.IdempotencyKeyFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Stateless cookie-JWT security (PRD AUTH-2..4, ARCHITECTURE §6.4): no server session, double-submit CSRF on
 * every state-changing request ({@code XSRF-TOKEN} cookie echoed in {@code X-CSRF-Token}), problem+json
 * 401/403, strict CSP. Endpoints declare roles with {@code @PreAuthorize}; anything not explicitly public
 * requires authentication.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /** Signature-authenticated server-to-server callbacks, exempt from CSRF (approved with live proctoring). */
    static final String INTERNAL_CALLBACKS = "/internal/**";

    /** Infrastructure paths reachable without authentication; modules contribute theirs as {@link PublicPaths} beans. */
    private static final String[] PUBLIC_PATHS = {
            "/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/error"
    };

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtService jwtService,
                                    List<AccessTokenRevocationCheck> revocationChecks,
                                    ProblemAuthHandlers problemHandlers,
                                    IdempotencyKeyFilter idempotencyKeyFilter,
                                    WebSecurityProperties webProps,
                                    List<PublicPaths> modulePublicPaths) throws Exception {
        String[] publicPaths = Stream.concat(
                        Arrays.stream(PUBLIC_PATHS),
                        modulePublicPaths.stream().flatMap(p -> p.patterns().stream()))
                .toArray(String[]::new);
        CookieCsrfTokenRepository csrfRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepository.setCookieName(AuthCookies.CSRF_COOKIE);
        csrfRepository.setHeaderName(AuthCookies.CSRF_HEADER);
        csrfRepository.setCookieCustomizer(cookie -> cookie.secure(true).sameSite("Strict").path("/"));

        http
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(f -> f.disable())
                .httpBasic(b -> b.disable())
                .logout(l -> l.disable())
                .requestCache(r -> r.disable())
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfRepository)
                        // Server-to-server callbacks (LiveKit webhook) carry no cookies; each verifies its own
                        // signature, and the proxy blocks /internal/* from public clients (ARCHITECTURE §6.5).
                        .ignoringRequestMatchers(INTERNAL_CALLBACKS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(publicPaths).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers))
                .headers(h -> h
                        .contentSecurityPolicy(csp -> csp.policyDirectives(webProps.contentSecurityPolicy()))
                        .frameOptions(f -> f.deny()))
                .addFilterBefore(new CookieJwtAuthFilter(jwtService, revocationChecks),
                        AnonymousAuthenticationFilter.class)
                .addFilterAfter(new CsrfCookieRenderingFilter(), CsrfFilter.class)
                .addFilterAfter(idempotencyKeyFilter, AuthorizationFilter.class);
        return http.build();
    }

    /** Resolves the deferred CSRF token on every response so the SPA always has a current XSRF-TOKEN cookie. */
    private static final class CsrfCookieRenderingFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
                token.getToken();
            }
            chain.doFilter(request, response);
        }
    }
}
