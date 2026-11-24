package com.examplatform.shared.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Where a request came from, for audit and rate limiting. The IP is the server-observed client address; behind
 * the proxy it is resolved from trusted forwarding headers by the servlet container
 * ({@code server.forward-headers-strategy=native}).
 */
public record RequestOrigin(String ip, String userAgent) {

    private static final int MAX_USER_AGENT = 512;

    public static RequestOrigin of(HttpServletRequest request) {
        String agent = request.getHeader("User-Agent");
        if (agent != null && agent.length() > MAX_USER_AGENT) {
            agent = agent.substring(0, MAX_USER_AGENT);
        }
        return new RequestOrigin(request.getRemoteAddr(), agent);
    }

    /** For actions started by the system rather than an HTTP request. */
    public static RequestOrigin system() {
        return new RequestOrigin(null, null);
    }
}
