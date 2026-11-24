package com.examplatform.shared.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Wire format of every integration event (ARCHITECTURE §5.4). Fields may only be added within a schema
 * version; a breaking change requires a new {@code type}.
 *
 * @param eventId       unique per event; consumers dedupe on it via {@code ProcessedEventGuard}
 * @param type          stable event type name, also sent as the Kafka {@code type} header
 * @param schemaVersion integer schema version of {@code payload}, starting at 1
 * @param occurredAt    when the state change happened (server clock)
 * @param aggregateId   the aggregate the event belongs to
 * @param traceparent   W3C trace context of the originating request, or {@code null}
 * @param payload       the event body
 */
public record EventEnvelope<T>(
        UUID eventId,
        String type,
        int schemaVersion,
        Instant occurredAt,
        UUID aggregateId,
        String traceparent,
        T payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(payload, "payload");
        if (type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be >= 1");
        }
    }
}
