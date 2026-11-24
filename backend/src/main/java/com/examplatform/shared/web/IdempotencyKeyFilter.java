package com.examplatform.shared.web;

import com.examplatform.shared.security.CurrentUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Honors the {@code Idempotency-Key} header on state-changing requests of authenticated users (ARCHITECTURE
 * §6.1; used by Submit and proctor/admin commands). A repeat with the same key and identical request replays
 * the stored response; the same key with a different request is rejected with 422.
 *
 * <p>Registered inside the security filter chain after authorization, so it never runs for rejected callers.
 */
public class IdempotencyKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9_-]{8,128}");
    private static final Set<String> METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final int MAX_BODY_BYTES = 256 * 1024;

    private final IdempotencyStore store;
    private final JsonMapper json;

    IdempotencyKeyFilter(IdempotencyStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getHeader(HEADER) == null || !METHODS.contains(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<CurrentUser> user = currentUser();
        if (user.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        String key = request.getHeader(HEADER);
        if (!KEY_FORMAT.matcher(key).matches()) {
            writeProblem(response, HttpStatus.BAD_REQUEST, ErrorCodes.MALFORMED_REQUEST,
                    "Idempotency-Key must be 8-128 characters of [A-Za-z0-9_-]");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            writeProblem(response, HttpStatus.CONTENT_TOO_LARGE, ErrorCodes.PAYLOAD_TOO_LARGE, "Request body too large");
            return;
        }
        String hash = requestHash(request, body);
        var userId = user.get().userId();

        Optional<IdempotencyStore.StoredResponse> stored = store.find(userId, key);
        if (stored.isPresent()) {
            replay(stored.get(), hash, response);
            return;
        }
        if (!store.markInProgress(userId, key)) {
            writeProblem(response, HttpStatus.CONFLICT, ErrorCodes.REQUEST_IN_PROGRESS,
                    "A request with this Idempotency-Key is still being processed");
            return;
        }
        var cachedResponse = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new CachedBodyRequest(request, body), cachedResponse);
            int status = cachedResponse.getStatus();
            if (status < 500 && status != HttpStatus.TOO_MANY_REQUESTS.value()) {
                store.save(userId, key, hash, status, jsonOrNull(cachedResponse.getContentAsByteArray()));
            }
        } finally {
            store.clearInProgress(userId, key);
            cachedResponse.copyBodyToResponse();
        }
    }

    private void replay(IdempotencyStore.StoredResponse stored, String hash, HttpServletResponse response)
            throws IOException {
        if (!stored.requestHash().equals(hash)) {
            writeProblem(response, HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.IDEMPOTENCY_KEY_REUSED,
                    "This Idempotency-Key was already used for a different request");
            return;
        }
        response.setStatus(stored.statusCode());
        response.setHeader("Idempotent-Replayed", "true");
        if (stored.responseBody() != null) {
            response.setContentType(stored.statusCode() >= 400
                    ? MediaType.APPLICATION_PROBLEM_JSON_VALUE
                    : MediaType.APPLICATION_JSON_VALUE);
            response.getOutputStream().write(stored.responseBody().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void writeProblem(HttpServletResponse response, HttpStatus status, String code, String detail)
            throws IOException {
        ProblemDetail problem = Problems.of(status, code, detail);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(json.writeValueAsBytes(problem));
    }

    private String jsonOrNull(byte[] content) {
        if (content.length == 0) {
            return null;
        }
        try {
            return json.readTree(content).toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Optional<CurrentUser> currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof CurrentUser user ? Optional.of(user) : Optional.empty();
    }

    private static String requestHash(HttpServletRequest request, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((request.getMethod() + ' ' + request.getRequestURI() + '?'
                    + (request.getQueryString() == null ? "" : request.getQueryString()) + '\n')
                    .getBytes(StandardCharsets.UTF_8));
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Re-exposes the already-consumed request body to downstream handlers. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("async reads are not supported");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
