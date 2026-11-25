package com.examplatform.support;

import com.examplatform.shared.security.AuthCookies;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * MockMvc wrapper that behaves like the SPA: cookie-only auth, double-submit CSRF header, and a stable client IP
 * per instance (random, so per-IP rate limits of different tests never collide).
 */
public final class ApiClient {

    /** The cookies a browser would hold after login or refresh. */
    public record Session(String accessToken, String refreshToken) {
    }

    private static final String CSRF = "it-csrf-token";

    private final MockMvc mvc;
    private final JsonMapper json;
    private final String ip;

    public ApiClient(WebApplicationContext context, JsonMapper json) {
        this.mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
        this.json = json;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        this.ip = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + (1 + random.nextInt(254));
    }

    /** Desktop Chrome, which the system check accepts (PRD §5.6 step 1). */
    public static final String DESKTOP_CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36";

    public ResultActions get(String path, Session session) throws Exception {
        return perform(MockMvcRequestBuilders.get(path), session);
    }

    public ResultActions post(String path, Session session) throws Exception {
        return perform(MockMvcRequestBuilders.post(path), session);
    }

    public ResultActions postJson(String path, Object body, Session session) throws Exception {
        return perform(withJson(MockMvcRequestBuilders.post(path), body), session);
    }

    public ResultActions patchJson(String path, Object body, Session session) throws Exception {
        return perform(withJson(MockMvcRequestBuilders.patch(path), body), session);
    }

    public ResultActions putJson(String path, Object body, Session session) throws Exception {
        return perform(withJson(MockMvcRequestBuilders.put(path), body), session);
    }

    public ResultActions perform(AbstractMockHttpServletRequestBuilder<?> request, Session session) throws Exception {
        List<Cookie> cookies = new ArrayList<>();
        cookies.add(new Cookie(AuthCookies.CSRF_COOKIE, CSRF));
        if (session != null && session.accessToken() != null) {
            cookies.add(new Cookie(AuthCookies.ACCESS_TOKEN, session.accessToken()));
        }
        if (session != null && session.refreshToken() != null) {
            cookies.add(new Cookie(AuthCookies.REFRESH_TOKEN, session.refreshToken()));
        }
        return mvc.perform(request
                .cookie(cookies.toArray(Cookie[]::new))
                .header(AuthCookies.CSRF_HEADER, CSRF)
                .with(r -> {
                    if (r.getHeader("User-Agent") == null) {
                        r.addHeader("User-Agent", DESKTOP_CHROME);
                    }
                    r.setRemoteAddr(ip);
                    return r;
                }));
    }

    /** Logs in and returns the session cookies; fails the test unless the login succeeds. */
    public Session login(String email, String password) throws Exception {
        MockHttpServletResponse response = postJson("/api/auth/login", Map.of("email", email, "password", password),
                null).andReturn().getResponse();
        if (response.getStatus() != 200) {
            throw new AssertionError("login failed with " + response.getStatus() + ": " + response.getContentAsString());
        }
        return sessionFrom(response);
    }

    /** Reads the auth cookies set on a response (empty values mean "cleared"). */
    public static Session sessionFrom(MockHttpServletResponse response) {
        return new Session(cookieValue(response, AuthCookies.ACCESS_TOKEN),
                cookieValue(response, AuthCookies.REFRESH_TOKEN));
    }

    /** The raw Set-Cookie header for a cookie name, to assert its attributes. */
    public static String setCookieHeader(MockHttpServletResponse response, String name) {
        return response.getHeaders("Set-Cookie").stream()
                .filter(h -> h.startsWith(name + "="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no Set-Cookie for " + name));
    }

    private MockHttpServletRequestBuilder withJson(MockHttpServletRequestBuilder request, Object body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }

    private static String cookieValue(MockHttpServletResponse response, String name) {
        return response.getHeaders("Set-Cookie").stream()
                .filter(h -> h.startsWith(name + "="))
                .map(h -> h.substring(name.length() + 1, h.contains(";") ? h.indexOf(';') : h.length()))
                .findFirst()
                .orElse(null);
    }
}
