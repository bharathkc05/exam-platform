package com.examplatform.identity.application;

import com.examplatform.shared.security.PublicPaths;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration(proxyBeanMethods = false)
class IdentityConfig {

    /**
     * Optional first-admin provisioning (no admin can exist before one is created). Values come from the
     * environment ({@code APP_BOOTSTRAP_ADMIN_*}); nothing happens once any ADMIN exists.
     */
    @ConfigurationProperties("app.bootstrap")
    record BootstrapProperties(String adminEmail, String adminName, String adminPassword) {
    }

    /** bcrypt by default; the {id} prefix lets the encoding be upgraded later without a migration (PRD AUTH-1). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    PublicPaths identityPublicPaths() {
        return PublicPaths.of(
                "/api/auth/csrf",
                "/api/auth/login",
                "/api/auth/refresh",
                "/api/auth/logout",
                "/api/auth/password/reset-request",
                "/api/auth/password/reset",
                "/api/auth/invite/accept",
                "/api/auth/signup",
                "/api/auth/providers",
                "/api/auth/google/start",
                "/api/auth/google/callback");
    }
}
