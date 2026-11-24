package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.AuthCookies;
import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/** PRD AUTH-1, AUTH-2, AUTH-3, AUTH-5 and AUD-1 (login auditing). */
class AuthFlowIT extends IdentityItSupport {

    @Test
    @DisplayName("AUTH-2: login sets HttpOnly; Secure; SameSite=Strict cookies and never returns tokens in the body")
    void loginSetsHardenedCookies() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);

        MockHttpServletResponse response = api.postJson("/api/auth/login",
                        Map.of("email", student.email().toUpperCase(), "password", student.password()), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn().getResponse();

        String access = ApiClient.setCookieHeader(response, AuthCookies.ACCESS_TOKEN);
        String refresh = ApiClient.setCookieHeader(response, AuthCookies.REFRESH_TOKEN);
        assertThat(access).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/", "Max-Age=900");
        assertThat(refresh).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/auth")
                .containsPattern("Max-Age=(28799|28800)");
        ApiClient.Session session = ApiClient.sessionFrom(response);
        assertThat(response.getContentAsString()).doesNotContain(session.accessToken(), session.refreshToken());

        api.get("/api/me", session).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(student.id().toString()));
        assertThat(auditCount(student.id(), "LOGIN_SUCCEEDED")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-1: wrong password and unknown account fail identically with INVALID_CREDENTIALS")
    void failuresAreIndistinguishable() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);

        String wrongPassword = api.postJson("/api/auth/login",
                        Map.of("email", student.email(), "password", "definitely-not-it"), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andReturn().getResponse().getContentAsString();
        String unknown = api.postJson("/api/auth/login",
                        Map.of("email", "nobody-" + ids.next() + "@it.example", "password", "whatever-password"), null)
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertThat(json.readTree(unknown)).isEqualTo(json.readTree(wrongPassword));
        assertThat(auditCount(student.id(), "LOGIN_FAILED")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-5: 5 failed logins lock the account; further attempts are rate-limited even with the right password")
    void lockoutAfterFiveFailures() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        for (int i = 0; i < 5; i++) {
            api.postJson("/api/auth/login", Map.of("email", student.email(), "password", "wrong-password-" + i), null)
                    .andExpect(status().isUnauthorized());
        }
        assertThat(userRepository.findById(student.id()).orElseThrow().isLocked(clock.instant())).isTrue();

        api.postJson("/api/auth/login", Map.of("email", student.email(), "password", student.password()), null)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    @DisplayName("AUTH-3: login without the CSRF header is rejected")
    void loginRequiresCsrf() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        org.springframework.test.web.servlet.MockMvc mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/login")
                        .contentType("application/json")
                        .content(json(Map.of("email", student.email(), "password", student.password()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/csrf"))
                .andExpect(status().isNoContent())
                .andExpect(result -> assertThat(result.getResponse().getHeaders("Set-Cookie"))
                        .anySatisfy(h -> assertThat(h).startsWith(AuthCookies.CSRF_COOKIE + "=")));
    }

    @Test
    @DisplayName("AUTH-2: refresh rotates both cookies; replaying a rotated token revokes the whole session")
    void refreshRotationAndReuseDetection() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        ApiClient.Session first = api.login(student.email(), student.password());

        MockHttpServletResponse refreshed = api.post("/api/auth/refresh", first)
                .andExpect(status().isNoContent()).andReturn().getResponse();
        ApiClient.Session second = ApiClient.sessionFrom(refreshed);
        assertThat(second.refreshToken()).isNotBlank().isNotEqualTo(first.refreshToken());
        assertThat(second.accessToken()).isNotBlank();
        api.get("/api/me", second).andExpect(status().isOk());

        api.post("/api/auth/refresh", first)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"));
        api.post("/api/auth/refresh", second)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"));
        assertThat(auditCount(student.id(), "REFRESH_TOKEN_REUSE")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-2: logout revokes the session's refresh family and clears the cookies")
    void logout() throws Exception {
        TestAccounts.Account proctor = accounts.active(Role.PROCTOR);
        ApiClient.Session session = api.login(proctor.email(), proctor.password());

        MockHttpServletResponse response = api.post("/api/auth/logout", session)
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertThat(ApiClient.setCookieHeader(response, AuthCookies.ACCESS_TOKEN)).contains("Max-Age=0");
        assertThat(ApiClient.setCookieHeader(response, AuthCookies.REFRESH_TOKEN)).contains("Max-Age=0");

        api.post("/api/auth/refresh", session).andExpect(status().isUnauthorized());
        assertThat(auditCount(proctor.id(), "LOGOUT")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-2: a missing or garbage refresh cookie is rejected without side effects")
    void garbageRefresh() throws Exception {
        api.post("/api/auth/refresh", new ApiClient.Session(null, "not-a-real-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        api.post("/api/auth/refresh", null).andExpect(status().isUnauthorized());
    }
}
