package com.examplatform.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.examplatform.audit.application.AuditWriter;
import com.examplatform.audit.application.ChainVerifier;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.JwtService;
import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import com.examplatform.support.IntegrationTestSupport;
import com.examplatform.support.TestIdentities;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** PRD AUD-1, AUD-2, AUD-3, AD-11 and P1 acceptance criteria 15 and 17 (no duplicate audit rows). */
class AuditChainIT extends IntegrationTestSupport {

    @Autowired AuditWriter writer;
    @Autowired ChainVerifier verifier;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;
    @Autowired JwtService jwt;
    @Autowired JsonMapper json;
    @Autowired WebApplicationContext context;
    @Autowired AuditTrail trail;
    @Autowired TransactionTemplate tx;

    private EventEnvelope<AuditEvent> event(String action) {
        UUID target = ids.next();
        return new EventEnvelope<>(ids.next(), AuditEvent.TYPE, 1, clock.instant(), target, null,
                new AuditEvent(null, "SYSTEM", action, "Test", target, null, null, "10.1.2.3", null,
                        Map.of("n", 1, "label", "it")));
    }

    private long rowsFor(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM audit.audit_logs WHERE event_id = :e").param("e", eventId)
                .query(Long.class).single();
    }

    @Test
    @DisplayName("AUD-3 / P1-AC17: events from the outbox reach the audit log through the single writer, once each")
    void fromOutboxOnce() throws Exception {
        EventEnvelope<AuditEvent> envelope = event("IT_APPEND");
        assertThat(writer.append(envelope)).isTrue();
        assertThat(writer.append(envelope)).as("redelivery").isFalse();
        assertThat(rowsFor(envelope.eventId())).isEqualTo(1);

        // A real audited action travels outbox → Kafka → audit-writer.
        UUID admin = TestIdentities.persistUser(jdbc, ids, Role.ADMIN);
        ApiClient api = new ApiClient(context, json);
        UUID student = TestIdentities.persistUser(jdbc, ids, Role.STUDENT);
        api.patchJson("/api/admin/users/" + student, Map.of("status", "DEACTIVATED"),
                new ApiClient.Session(jwt.issue(admin, Role.ADMIN, "sid-" + admin), null));
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("""
                        SELECT count(*) FROM audit.audit_logs WHERE action = 'USER_DEACTIVATED' AND target_id = :u
                        """).param("u", student).query(Long.class).single() == 1);
    }

    @Test
    @DisplayName("P1-AC15 / AUD-2: verification passes on the untampered chain and fails at a modified row")
    void tamperDetection() throws Exception {
        EventEnvelope<AuditEvent> envelope = event("IT_TAMPER_TARGET");
        writer.append(envelope);
        writer.append(event("IT_AFTER_TARGET"));
        long seq = jdbc.sql("SELECT seq FROM audit.audit_logs WHERE event_id = :e").param("e", envelope.eventId())
                .query(Long.class).single();

        ChainVerifier.Report clean = verifier.verify();
        assertThat(clean.valid()).as(clean.problem()).isTrue();
        assertThat(clean.rowsChecked()).isGreaterThanOrEqualTo(2);

        assertThatThrownBy(() -> jdbc.sql("UPDATE audit.audit_logs SET reason = 'x' WHERE seq = :s").param("s", seq).update())
                .as("the app role has no UPDATE on the audit log").isInstanceOf(RuntimeException.class);

        try (Connection owner = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "exam_owner", OWNER_PASSWORD);
             Statement sql = owner.createStatement()) {
            sql.execute("ALTER TABLE audit.audit_logs DISABLE TRIGGER trg_audit_immutable");
            try {
                sql.executeUpdate("UPDATE audit.audit_logs SET details = '{\"n\":2,\"label\":\"it\"}' WHERE seq = " + seq);
                ChainVerifier.Report tampered = verifier.verify();
                assertThat(tampered.valid()).isFalse();
                assertThat(tampered.firstBrokenSeq()).isEqualTo(seq);
                assertThat(tampered.problem()).contains("does not match its hash");
            } finally {
                sql.executeUpdate("UPDATE audit.audit_logs SET details = '{\"n\":1,\"label\":\"it\"}' WHERE seq = " + seq);
                sql.execute("ALTER TABLE audit.audit_logs ENABLE TRIGGER trg_audit_immutable");
            }
        }
        assertThat(verifier.verify().valid()).as("restored").isTrue();
    }

    @Test
    @DisplayName("AUD-2: the audit log rejects UPDATE and DELETE even for its owner while the trigger is active")
    void appendOnlyTrigger() throws Exception {
        EventEnvelope<AuditEvent> envelope = event("IT_TRIGGER");
        writer.append(envelope);
        try (Connection owner = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "exam_owner", OWNER_PASSWORD);
             Statement sql = owner.createStatement()) {
            assertThatThrownBy(() -> sql.executeUpdate("DELETE FROM audit.audit_logs WHERE event_id = '" + envelope.eventId() + "'"))
                    .hasMessageContaining("append-only");
        }
        assertThat(rowsFor(envelope.eventId())).isEqualTo(1);
    }

    @Test
    @DisplayName("P1-AC17 / AD-2: an app killed after Kafka accepted an event but before marking it published re-sends it on restart; the audit log still holds it once")
    void crashBeforeMarkingPublished() {
        UUID target = ids.next();
        tx.executeWithoutResult(s -> trail.record(new AuditEvent(null, "SYSTEM", "IT_CRASH_REPLAY", "Test", target, null,
                null, null, null, Map.of())));
        String unpublished = "SELECT count(*) FROM infra.outbox_events WHERE aggregate_id = :t AND published_at IS NULL";
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql(unpublished).param("t", target).query(Long.class).single() == 0);
        String audited = "SELECT count(*) FROM audit.audit_logs WHERE action = 'IT_CRASH_REPLAY' AND target_id = :t";
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql(audited).param("t", target).query(Long.class).single() == 1);

        // The crash: the row looks unpublished again, exactly as if the process died before markPublished committed.
        jdbc.sql("UPDATE infra.outbox_events SET published_at = NULL WHERE aggregate_id = :t").param("t", target).update();
        jdbc.sql("NOTIFY outbox_new").update();
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql(unpublished).param("t", target).query(Long.class).single() == 0);

        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql(audited).param("t", target).query(Long.class).single() == 1);
        assertThat(verifier.verify().valid()).isTrue();
    }
}
