package com.examplatform.shared.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts a {@code requestId} in the logging MDC and echoes it as {@code X-Request-Id} (PRD NFR-11). A client- or
 * proxy-supplied id is reused only if it looks like an id, so log lines cannot be forged through the header.
 * Requests on an attempt or exam resource also log its {@code attemptId} / {@code examId} (ARCHITECTURE §7.4),
 * taken from the path only when it is a UUID.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestCorrelationFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Request-Id";
    static final String MDC_KEY = "requestId";
    static final String MDC_ATTEMPT_ID = "attemptId";
    static final String MDC_EXAM_ID = "examId";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private static final String UUID_PATTERN = "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";
    private static final Pattern ATTEMPT_PATH = Pattern.compile("/attempts/" + UUID_PATTERN + "(?:/|$)");
    private static final Pattern EXAM_PATH = Pattern.compile("/exams/" + UUID_PATTERN + "(?:/|$)");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String requestId = incoming != null && SAFE_ID.matcher(incoming).matches()
                ? incoming
                : UUID.randomUUID().toString();
        MDC.put(MDC_KEY, requestId);
        String path = request.getRequestURI();
        putPathId(ATTEMPT_PATH, path, MDC_ATTEMPT_ID);
        putPathId(EXAM_PATH, path, MDC_EXAM_ID);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
            MDC.remove(MDC_ATTEMPT_ID);
            MDC.remove(MDC_EXAM_ID);
        }
    }

    private static void putPathId(Pattern pattern, String path, String key) {
        Matcher m = path == null ? null : pattern.matcher(path);
        if (m != null && m.find()) {
            MDC.put(key, m.group(1).toLowerCase(java.util.Locale.ROOT));
        }
    }
}
