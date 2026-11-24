package com.examplatform.identity;

import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.ApiClient;
import com.examplatform.support.IntegrationTestSupport;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** Common wiring for identity integration tests: an SPA-like client, account seeding and audit lookups. */
abstract class IdentityItSupport extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired JsonMapper json;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired TransactionTemplate tx;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;
    @Autowired JdbcClient jdbc;

    ApiClient api;
    TestAccounts accounts;

    @BeforeEach
    void identitySetUp() {
        api = new ApiClient(context, json);
        accounts = new TestAccounts(userRepository, passwordEncoder, tx, ids, clock);
    }

    /** Audit events recorded through the outbox (AUD-1/AUD-3) for one aggregate and action. */
    long auditCount(UUID aggregateId, String action) {
        return jdbc.sql("""
                        SELECT count(*) FROM infra.outbox_events
                         WHERE topic = 'audit.trail.immutable'
                           AND aggregate_id = :id
                           AND payload -> 'payload' ->> 'action' = :action
                        """)
                .param("id", aggregateId)
                .param("action", action)
                .query(Long.class)
                .single();
    }

    String json(Object value) {
        return json.writeValueAsString(value);
    }
}
