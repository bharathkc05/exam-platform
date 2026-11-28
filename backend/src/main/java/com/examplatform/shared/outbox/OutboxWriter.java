package com.examplatform.shared.outbox;

import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.ids.UuidV7;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends integration events to {@code infra.outbox_events} inside the caller's transaction (CLAUDE.md
 * invariant 7, PRD AUD-3). The only sanctioned way for application code to emit a cross-module event.
 *
 * <p>An envelope without a {@code traceparent} gets the W3C context of the span that is current when it is written
 * (an HTTP request, a scheduled job or a Kafka listener), so consumers continue the same trace (ARCHITECTURE §7.4).
 */
@Component
public class OutboxWriter {

    static final String HEADER_EVENT_ID = "eventId";
    static final String HEADER_TYPE = "type";
    static final String HEADER_SCHEMA_VERSION = "schemaVersion";
    static final String HEADER_TRACEPARENT = "traceparent";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final UuidV7 ids;
    private final EntityManager entityManager;
    private final ObjectProvider<Tracer> tracer;

    public OutboxWriter(JdbcClient jdbc, JsonMapper json, UuidV7 ids, EntityManager entityManager,
                        ObjectProvider<Tracer> tracer) {
        this.jdbc = jdbc;
        this.json = json;
        this.ids = ids;
        this.entityManager = entityManager;
        this.tracer = tracer;
    }

    /**
     * @param topic         a constant from {@code Topics}
     * @param messageKey    Kafka key; {@code attemptId} unless ARCHITECTURE §5.4 says otherwise
     * @param aggregateType the aggregate kind that produced the event (e.g. {@code ExamAttempt})
     * @param envelope      the event
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String messageKey, String aggregateType, EventEnvelope<?> event) {
        EventEnvelope<?> envelope = withTraceparent(event);
        // Flush pending aggregate updates first: their row locks and @Version checks then happen before the
        // outbox timestamp is taken. Two transactions on the same aggregate are serialized by that row lock,
        // so clock_timestamp() orders their events the same way their commits are ordered (per-key order).
        entityManager.flush();

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HEADER_EVENT_ID, envelope.eventId().toString());
        headers.put(HEADER_TYPE, envelope.type());
        headers.put(HEADER_SCHEMA_VERSION, Integer.toString(envelope.schemaVersion()));
        if (envelope.traceparent() != null) {
            headers.put(HEADER_TRACEPARENT, envelope.traceparent());
        }

        jdbc.sql("""
                INSERT INTO infra.outbox_events
                  (id, created_at, aggregate_type, aggregate_id, topic, message_key, event_type, payload, headers)
                VALUES
                  (:id, clock_timestamp(), :aggregateType, :aggregateId, :topic, :messageKey, :eventType,
                   CAST(:payload AS jsonb), CAST(:headers AS jsonb))
                """)
                .param("id", ids.next())
                .param("aggregateType", aggregateType)
                .param("aggregateId", envelope.aggregateId())
                .param("topic", topic)
                .param("messageKey", messageKey)
                .param("eventType", envelope.type())
                .param("payload", json.writeValueAsString(envelope))
                .param("headers", json.writeValueAsString(headers))
                .update();
    }

    private EventEnvelope<?> withTraceparent(EventEnvelope<?> e) {
        if (e.traceparent() != null) {
            return e;
        }
        String traceparent = currentTraceparent();
        return traceparent == null ? e : new EventEnvelope<>(e.eventId(), e.type(), e.schemaVersion(),
                e.occurredAt(), e.aggregateId(), traceparent, e.payload());
    }

    /**
     * {@code 00-<traceId>-<spanId>-<flags>} of the current span, or null outside any trace. Unsampled spans propagate
     * too (flags {@code 00}), so the consumer makes the same sampling decision; {@code Span.isNoop()} cannot be used
     * because it is also true for an unsampled (non-recording) span.
     */
    private String currentTraceparent() {
        Tracer current = tracer.getIfAvailable();
        Span span = current == null ? null : current.currentSpan();
        TraceContext context = span == null ? null : span.context();
        if (context == null || !valid(context.traceId(), 32) || !valid(context.spanId(), 16)) {
            return null;
        }
        return "00-" + context.traceId() + "-" + context.spanId() + "-"
                + (Boolean.TRUE.equals(context.sampled()) ? "01" : "00");
    }

    private static boolean valid(String hex, int length) {
        return hex != null && hex.length() == length && !hex.chars().allMatch(c -> c == '0');
    }
}
