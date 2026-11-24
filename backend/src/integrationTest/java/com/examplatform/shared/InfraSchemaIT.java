package com.examplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.support.IntegrationTestSupport;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** ARCHITECTURE §6.4.8: the app connects as {@code exam_app} with least privilege. */
class InfraSchemaIT extends IntegrationTestSupport {

    @Autowired JdbcClient jdbc;
    @Autowired Clock clock;

    @Test
    @DisplayName("ARCH §6.4.8: the app role runs as exam_app, not the schema owner")
    void connectsAsAppRole() {
        assertThat(jdbc.sql("SELECT current_user").query(String.class).single()).isEqualTo("exam_app");
    }

    @Test
    @DisplayName("ARCH §6.4.8: the app cannot delete outbox rows, through the parent or a partition")
    void outboxIsNotDeletable() {
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM infra.outbox_events").update())
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("permission denied");
        String today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM infra.outbox_events_p" + today).update())
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("permission denied");
    }

    @Test
    @DisplayName("ARCH §6.4.8: the app has no DDL rights but can extend partitions through the definer function")
    void partitionsViaDefinerFunctionOnly() {
        assertThatThrownBy(() -> jdbc.sql("CREATE TABLE infra.should_fail (id int)").update())
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("permission denied");
        jdbc.sql("SELECT infra.ensure_range_partitions('infra.outbox_events'::regclass, interval '1 day', 9)")
                .query((rs, n) -> 1).list();
        Long partitions = jdbc.sql("""
                        SELECT count(*) FROM pg_inherits WHERE inhparent = 'infra.outbox_events'::regclass
                        """).query(Long.class).single();
        assertThat(partitions).isGreaterThanOrEqualTo(10);
    }

    @Test
    @DisplayName("ARCH §5.1: Flyway history is not readable by the app role")
    void flywayHistoryHidden() {
        assertThatThrownBy(() -> jdbc.sql("SELECT count(*) FROM infra.flyway_schema_history").query(Long.class).single())
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("permission denied");
    }
}
