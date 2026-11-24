package com.examplatform.shared.web;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exposes {@link IdempotencyKeyFilter} for the security filter chain while keeping Spring Boot from also
 * registering it as a plain servlet filter (where it would run before authentication).
 */
@Configuration(proxyBeanMethods = false)
class IdempotencyConfig {

    @Bean
    IdempotencyKeyFilter idempotencyKeyFilter(IdempotencyStore store, JsonMapper json) {
        return new IdempotencyKeyFilter(store, json);
    }

    @Bean
    FilterRegistrationBean<IdempotencyKeyFilter> idempotencyKeyFilterServletRegistration(IdempotencyKeyFilter filter) {
        FilterRegistrationBean<IdempotencyKeyFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
