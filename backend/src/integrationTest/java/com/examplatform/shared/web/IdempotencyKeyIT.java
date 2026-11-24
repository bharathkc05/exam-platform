package com.examplatform.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.AuthCookies;
import com.examplatform.shared.security.JwtService;
import com.examplatform.shared.security.Role;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TestEndpoints;
import com.examplatform.support.TestIdentities;
import org.springframework.jdbc.core.simple.JdbcClient;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** ARCHITECTURE §6.1: Idempotency-Key replays for Submit and proctor/admin commands. */
class IdempotencyKeyIT extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwt;
    @Autowired UuidV7 ids;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    private MockMvc mvc;
    private Cookie access;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        access = new Cookie(AuthCookies.ACCESS_TOKEN,
                jwt.issue(TestIdentities.persistUser(jdbc, ids, Role.PROCTOR), Role.PROCTOR, "sid"));
    }

    private MockHttpServletRequestBuilder echo(String key, String body) {
        return post("/api/test/echo")
                .cookie(access, new Cookie(AuthCookies.CSRF_COOKIE, "t"))
                .header(AuthCookies.CSRF_HEADER, "t")
                .header(IdempotencyKeyFilter.HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    @DisplayName("LIV-3: a retried command with the same Idempotency-Key replays the response without re-executing")
    void replaysStoredResponse() throws Exception {
        String key = "key-" + UUID.randomUUID();
        String first = mvc.perform(echo(key, "{\"reason\":\"x\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        int invocationsAfterFirst = TestEndpoints.echoInvocations();

        String second = mvc.perform(echo(key, "{\"reason\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        // Stored as jsonb, so formatting may differ; the JSON value must be identical.
        assertThat(json.readTree(second)).isEqualTo(json.readTree(first));
        assertThat(TestEndpoints.echoInvocations()).isEqualTo(invocationsAfterFirst);
    }

    @Test
    @DisplayName("ARCH §6.1: reusing a key for a different request is rejected with 422")
    void differentRequestRejected() throws Exception {
        String key = "key-" + UUID.randomUUID();
        mvc.perform(echo(key, "{\"reason\":\"x\"}")).andExpect(status().isOk());
        mvc.perform(echo(key, "{\"reason\":\"y\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    @DisplayName("ARCH §6.1: malformed keys are rejected with 400")
    void malformedKey() throws Exception {
        mvc.perform(echo("bad key!", "{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }
}
