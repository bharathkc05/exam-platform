package com.examplatform.shared.time;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The single source of "now" for application code. Domain and application classes inject {@link Clock};
 * tests replace it with a fixed clock. Never call {@code Instant.now()} directly.
 */
@Configuration(proxyBeanMethods = false)
public class ClockProvider {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
