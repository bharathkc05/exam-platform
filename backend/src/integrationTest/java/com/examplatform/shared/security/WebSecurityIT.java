package com.examplatform.shared.security;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TestIdentities;
import org.springframework.jdbc.core.simple.JdbcClient;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import testsupport.MutableClock;

/** PRD AUTH-2..4, ARCHITECTURE §6.1/§6.4: cookie-only auth, double-submit CSRF, problem+json errors. */
class WebSecurityIT extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwt;
    @Autowired JwtProperties jwtProperties;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;
    @Autowired JdbcClient jdbc;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
    }

    private Cookie accessCookie(Role role) {
        UUID userId = TestIdentities.persistUser(jdbc, ids, role);
        return new Cookie(AuthCookies.ACCESS_TOKEN, jwt.issue(userId, role, "sid-" + UUID.randomUUID()));
    }

    @Test
    @DisplayName("NFR-11: health probes are public")
    void healthIsPublic() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("AUTH-4: unauthenticated API calls get 401 problem+json UNAUTHENTICATED")
    void unauthenticated() throws Exception {
        mvc.perform(get("/api/test/whoami"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    @DisplayName("AUTH-2: the access_token cookie authenticates; the bearer header is not accepted")
    void cookieAuthenticates() throws Exception {
        Cookie cookie = accessCookie(Role.STUDENT);
        mvc.perform(get("/api/test/whoami").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(cookie().exists(AuthCookies.CSRF_COOKIE));
        mvc.perform(get("/api/test/whoami").header("Authorization", "Bearer " + cookie.getValue()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("AUTH-2: an expired access token yields TOKEN_EXPIRED so the SPA refreshes")
    void expiredToken() throws Exception {
        JwtService past = new JwtService(jwtProperties, new MutableClock(clock.instant().minus(Duration.ofMinutes(20))));
        Cookie cookie = new Cookie(AuthCookies.ACCESS_TOKEN, past.issue(ids.next(), Role.STUDENT, "sid"));
        mvc.perform(get("/api/test/whoami").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_EXPIRED"));
    }

    @Test
    @DisplayName("AUTH-3: state-changing requests without the CSRF header are rejected with CSRF_INVALID")
    void csrfRequired() throws Exception {
        mvc.perform(post("/api/test/echo").cookie(accessCookie(Role.STUDENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post("/api/test/echo").cookie(accessCookie(Role.STUDENT), new Cookie(AuthCookies.CSRF_COOKIE, "a"))
                        .header(AuthCookies.CSRF_HEADER, "b")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }

    @Test
    @DisplayName("AUTH-3: matching XSRF-TOKEN cookie and X-CSRF-Token header pass")
    void csrfDoubleSubmit() throws Exception {
        mvc.perform(post("/api/test/echo")
                        .cookie(accessCookie(Role.STUDENT), new Cookie(AuthCookies.CSRF_COOKIE, "token-123"))
                        .header(AuthCookies.CSRF_HEADER, "token-123")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"a\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body.a").value(1));
    }

    @Test
    @DisplayName("AUTH-4: role checks deny other roles with 403 FORBIDDEN")
    void roleEnforced() throws Exception {
        mvc.perform(get("/api/test/admin-only").cookie(accessCookie(Role.EXAMINER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/test/admin-only").cookie(accessCookie(Role.ADMIN)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("NFR-6: strict CSP and frame denial on API responses")
    void securityHeaders() throws Exception {
        mvc.perform(get("/api/test/whoami").cookie(accessCookie(Role.STUDENT)))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self' 'wasm-unsafe-eval'")))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    @DisplayName("ARCH §6.1: 409 carries a stable code and currentState")
    void conflictCarriesCurrentState() throws Exception {
        mvc.perform(post("/api/test/conflict").cookie(accessCookie(Role.STUDENT), new Cookie(AuthCookies.CSRF_COOKIE, "t"))
                        .header(AuthCookies.CSRF_HEADER, "t"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEST_CONFLICT"))
                .andExpect(jsonPath("$.currentState").value("PAUSED_BY_PROCTOR"));
    }

    @Test
    @DisplayName("ARCH §6.1: validation errors are VALIDATION_FAILED with field details")
    void validationProblem() throws Exception {
        mvc.perform(post("/api/test/validated").cookie(accessCookie(Role.STUDENT), new Cookie(AuthCookies.CSRF_COOKIE, "t"))
                        .header(AuthCookies.CSRF_HEADER, "t")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("name"));
    }

    @Test
    @DisplayName("NFR-7: unexpected errors are a generic 500 that leaks no internals")
    void internalErrorDoesNotLeak() throws Exception {
        mvc.perform(get("/api/test/boom").cookie(accessCookie(Role.STUDENT)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(content().string(not(containsString("internal detail"))));
    }

    @Test
    @DisplayName("ARCH §6.1: unknown routes are 404 NOT_FOUND problem+json")
    void notFound() throws Exception {
        mvc.perform(get("/api/does-not-exist").cookie(accessCookie(Role.STUDENT)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
