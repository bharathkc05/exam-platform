package com.examplatform.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TraceProbeListener;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/** PRD NFR-11 and ARCHITECTURE §7.4: trace propagation through the outbox and Kafka, and the exam-day meters. */
class ObservabilityIT extends IntegrationTestSupport {

    @Autowired OutboxWriter writer;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;
    @Autowired Tracer tracer;
    @Autowired WebApplicationContext context;

    @Test
    @DisplayName("NFR-11 / §7.4: an event written inside a span (sampled or not) carries its traceparent, and the consumer continues that trace")
    void traceContinuesThroughOutboxAndKafka() {
        UUID attempt = ids.next();
        EventEnvelope<Map<String, Object>> envelope = envelope(attempt);
        Span span = tracer.nextSpan().name("it-request").start();
        String traceId = span.context().traceId();
        String spanId = span.context().spanId();
        Tracer.SpanInScope scope = tracer.withSpan(span);
        try {
            tx.executeWithoutResult(s ->
                    writer.append(Topics.ATTEMPT_LIFECYCLE, attempt.toString(), "ExamAttempt", envelope));
        } finally {
            scope.close();
            span.end();
        }

        Map<String, Object> row = jdbc.sql("""
                        SELECT headers->>'traceparent' AS header, payload->>'traceparent' AS payload
                          FROM infra.outbox_events WHERE headers->>'eventId' = :eventId
                        """)
                .param("eventId", envelope.eventId().toString()).query().singleRow();
        assertThat((String) row.get("header")).matches("00-" + traceId + "-" + spanId + "-0[01]");
        assertThat(row.get("payload")).isEqualTo(row.get("header"));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(TraceProbeListener.traceOf(envelope.eventId().toString())).contains(traceId));
    }

    @Test
    @DisplayName("NFR-11: an event written outside any trace has no traceparent header")
    void noTraceNoHeader() {
        UUID attempt = ids.next();
        EventEnvelope<Map<String, Object>> envelope = envelope(attempt);
        tx.executeWithoutResult(s ->
                writer.append(Topics.ATTEMPT_LIFECYCLE, attempt.toString(), "ExamAttempt", envelope));

        String header = jdbc.sql("SELECT headers->>'traceparent' FROM infra.outbox_events WHERE headers->>'eventId' = :e")
                .param("e", envelope.eventId().toString()).query((rs, n) -> java.util.Optional.ofNullable(rs.getString(1))).single().orElse(null);
        assertThat(header).isNull();
    }

    @Test
    @DisplayName("NFR-11: the Prometheus endpoint exposes the exam-day meters (active attempts, snapshots, outbox, WebSocket sessions)")
    void examDayMetersAreScraped() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String body = mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .contains("exam_attempts_active{application=\"exam-platform\",state=\"IN_PROGRESS\"}")
                .contains("exam_attempts_active{application=\"exam-platform\",state=\"PAUSED_BY_PROCTOR\"}")
                .contains("snapshot_job_progress{application=\"exam-platform\",kind=\"pending\"}")
                .contains("outbox_backlog")
                .contains("outbox_publish_latency_seconds_bucket")
                .contains("ws_sessions");
    }

    private EventEnvelope<Map<String, Object>> envelope(UUID aggregate) {
        return new EventEnvelope<>(ids.next(), "TestEvent", 1, clock.instant(), aggregate, null, Map.of("seq", 1));
    }
}
