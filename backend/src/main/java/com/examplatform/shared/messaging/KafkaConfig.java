package com.examplatform.shared.messaging;

import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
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
 * While a record is processed, its {@code eventId} and message key are in the logging MDC (PRD NFR-11).
 */
@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    static final String MDC_EVENT_ID = "eventId";
    static final String MDC_MESSAGE_KEY = "messageKey";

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

    /** Logs every consumer line with the record's {@code eventId} and key (usually the attemptId, §5.4). */
    @Bean
    RecordInterceptor<String, String> mdcRecordInterceptor() {
        return new RecordInterceptor<>() {
            @Override
            public ConsumerRecord<String, String> intercept(ConsumerRecord<String, String> record,
                                                            Consumer<String, String> consumer) {
                Header eventId = record.headers().lastHeader("eventId");
                if (eventId != null) {
                    MDC.put(MDC_EVENT_ID, new String(eventId.value(), StandardCharsets.UTF_8));
                }
                if (record.key() != null) {
                    MDC.put(MDC_MESSAGE_KEY, record.key());
                }
                return record;
            }

            @Override
            public void afterRecord(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
                MDC.remove(MDC_EVENT_ID);
                MDC.remove(MDC_MESSAGE_KEY);
            }
        };
    }
}
