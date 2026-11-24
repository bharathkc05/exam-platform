package com.examplatform.shared.outbox;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/** One unpublished outbox row as read by the relay. {@code payload} is the serialized {@code EventEnvelope}. */
record OutboxRow(
        UUID id,
        OffsetDateTime createdAt,
        String topic,
        String messageKey,
        String payload,
        Map<String, String> headers) {

    OutboxRow {
        headers = Map.copyOf(headers);
    }
}
