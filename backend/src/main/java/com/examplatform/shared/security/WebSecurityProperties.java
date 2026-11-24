package com.examplatform.shared.security;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Public origins used for the WebSocket Origin allow-list and the Content Security Policy (ARCHITECTURE §6.4.7).
 *
 * @param publicOrigin the SPA origin, e.g. {@code https://exam.localhost}
 * @param filesOrigin  the public object-storage origin, e.g. {@code https://files.exam.localhost}
 * @param liveOrigin   the LiveKit signaling origin, e.g. {@code wss://live.exam.localhost}
 */
@Validated
@ConfigurationProperties("app.web")
public record WebSecurityProperties(
        @NotBlank String publicOrigin,
        @NotBlank String filesOrigin,
        @NotBlank String liveOrigin) {

    String contentSecurityPolicy() {
        return String.join("; ",
                "default-src 'self'",
                "connect-src 'self' " + filesOrigin + " " + liveOrigin,
                "img-src 'self' blob: " + filesOrigin,
                "worker-src 'self' blob:",
                "script-src 'self' 'wasm-unsafe-eval'",
                "frame-ancestors 'none'");
    }
}
