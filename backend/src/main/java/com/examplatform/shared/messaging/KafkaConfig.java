package com.examplatform.shared.messaging;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.converter.JacksonJsonMessageConverter;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumer-side Kafka wiring (ARCHITECTURE §5.4). Producer and consumer client properties live in
 * {@code application.yml}; Spring Boot applies these beans to the default listener container factory.
 *
 * <p>Records are acknowledged after the listener returns, i.e. after the listener's transaction committed.
 * Processing failures are retried with capped exponential backoff and never skipped, so an at-least-once
 * consumer cannot silently lose an event. Undeserializable records are logged and skipped by the handler.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    /** Converts the JSON string value to the listener's declared parameter type, e.g. {@code EventEnvelope<X>}. */
    @Bean
    RecordMessageConverter recordMessageConverter(JsonMapper jsonMapper) {
        return new JacksonJsonMessageConverter(jsonMapper);
    }

    @Bean
    CommonErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(30_000L);
        return new DefaultErrorHandler(backOff);
    }
}
