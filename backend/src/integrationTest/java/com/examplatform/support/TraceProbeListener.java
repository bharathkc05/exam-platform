package com.examplatform.support;

import com.examplatform.shared.events.Topics;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Test-only consumer that records the trace each record is processed in, keyed by eventId (ARCHITECTURE §7.4). */
@Component
public class TraceProbeListener {

    private static final Map<String, String> TRACE_BY_EVENT = new ConcurrentHashMap<>();

    private final Tracer tracer;

    TraceProbeListener(Tracer tracer) {
        this.tracer = tracer;
    }

    @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "it-trace-probe")
    void on(ConsumerRecord<String, String> record) {
        Header eventId = record.headers().lastHeader("eventId");
        Span span = tracer.currentSpan();
        if (eventId != null && span != null) {
            TRACE_BY_EVENT.put(new String(eventId.value(), StandardCharsets.UTF_8), span.context().traceId());
        }
    }

    public static Optional<String> traceOf(String eventId) {
        return Optional.ofNullable(TRACE_BY_EVENT.get(eventId));
    }
}
