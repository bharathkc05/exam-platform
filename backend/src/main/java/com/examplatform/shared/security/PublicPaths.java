package com.examplatform.shared.security;

import java.util.List;

/**
 * Request paths a module exposes without authentication (for example login and invite acceptance). Each
 * module contributes a bean; {@link SecurityConfig} permits the union. CSRF protection still applies.
 */
public record PublicPaths(List<String> patterns) {

    public PublicPaths {
        patterns = List.copyOf(patterns);
    }

    public static PublicPaths of(String... patterns) {
        return new PublicPaths(List.of(patterns));
    }
}
