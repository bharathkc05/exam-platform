package com.examplatform.shared.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OutboxRelayIT extends IntegrationTestSupport {

    @Autowired OutboxWriter writer;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;
    @Autowired JsonMapper json;

    @Test
    @DisplayName("AUD-3 / AD-2: committed events reach Kafka in per-key order with envelope headers")
    void publishesInPerKeyOrder() {
        UUID attemptA = ids.next();
        UUID attemptB = ids.next();
        List<UUID> eventIds = new ArrayList<>();
        for (int seq = 1; seq <= 5; seq++) {
            eventIds.add(append(attemptA, seq));
            eventIds.add(append(attemptB, seq));
        }

        List<ConsumerRecord<String, String>> records = consume(Topics.ATTEMPT_LIFECYCLE, Set.of(attemptA, attemptB), 10);

        for (UUID attempt : List.of(attemptA, attemptB)) {
            List<Integer> order = records.stream()
                    .filter(r -> r.key().equals(attempt.toString()))
                    .map(r -> json.readTree(r.value()).get("payload").get("seq").asInt())
                    .toList();
            assertThat(order).as("order for %s", attempt).containsExactly(1, 2, 3, 4, 5);
        }
        ConsumerRecord<String, String> first = records.stream()
                .filter(r -> header(r, "eventId").equals(eventIds.getFirst().toString())).findFirst().orElseThrow();
        assertThat(header(first, "type")).isEqualTo("TestEvent");
        assertThat(header(first, "schemaVersion")).isEqualTo("1");
        JsonNode envelope = json.readTree(first.value());
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(attemptA.toString());

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.sql("""
                        SELECT count(*) FROM infra.outbox_events
                         WHERE aggregate_id IN (:a, :b) AND published_at IS NULL
                        """).param("a", attemptA).param("b", attemptB).query(Long.class).single()).isZero());
    }

    @Test
    @DisplayName("AUD-3 / invariant 7: a rolled-back transaction leaves no outbox row")
    void rollbackWritesNothing() {
        UUID aggregate = ids.next();
        tx.executeWithoutResult(status -> {
            writer.append(Topics.ATTEMPT_LIFECYCLE, aggregate.toString(), "ExamAttempt", envelope(aggregate, 1));
            status.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT count(*) FROM infra.outbox_events WHERE aggregate_id = :id")
                .param("id", aggregate).query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("Invariant 7: OutboxWriter refuses to run outside a transaction")
    void requiresTransaction() {
        UUID aggregate = ids.next();
        assertThatThrownBy(() -> writer.append(Topics.ATTEMPT_LIFECYCLE, aggregate.toString(), "ExamAttempt",
                envelope(aggregate, 1)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("ARCH §5.4: P1 topics exist with the documented partition counts")
    void topicsDeclared() throws Exception {
        Properties props = new Properties();
        props.put("bootstrap.servers", KAFKA.getBootstrapServers());
        try (AdminClient admin = AdminClient.create(props)) {
            Map<String, TopicDescription> topics = admin.describeTopics(List.of(
                    Topics.EXAM_LIFECYCLE, Topics.ATTEMPT_LIFECYCLE, Topics.TELEMETRY_FLAGGED,
                    Topics.REVIEW_LIFECYCLE, Topics.AUDIT_TRAIL)).allTopicNames().get();
            Map<String, Integer> partitions = topics.entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().partitions().size()));
            assertThat(partitions).containsExactlyInAnyOrderEntriesOf(Map.of(
                    Topics.EXAM_LIFECYCLE, 3,
                    Topics.ATTEMPT_LIFECYCLE, 12,
                    Topics.TELEMETRY_FLAGGED, 12,
                    Topics.REVIEW_LIFECYCLE, 6,
                    Topics.AUDIT_TRAIL, 1));
        }
    }

    private UUID append(UUID aggregate, int seq) {
        EventEnvelope<Map<String, Object>> envelope = envelope(aggregate, seq);
        tx.executeWithoutResult(status ->
                writer.append(Topics.ATTEMPT_LIFECYCLE, aggregate.toString(), "ExamAttempt", envelope));
        return envelope.eventId();
    }

    private EventEnvelope<Map<String, Object>> envelope(UUID aggregate, int seq) {
        return new EventEnvelope<>(ids.next(), "TestEvent", 1, clock.instant(), aggregate, null, Map.of("seq", seq));
    }

    private static List<ConsumerRecord<String, String>> consume(String topic, Set<UUID> keys, int expected) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        Set<String> keyStrings = keys.stream().map(UUID::toString).collect(Collectors.toSet());
        List<ConsumerRecord<String, String>> received = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                consumer.poll(Duration.ofMillis(250)).forEach(r -> {
                    if (keyStrings.contains(r.key())) {
                        received.add(r);
                    }
                });
                return received.size() >= expected;
            });
        }
        return received;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
