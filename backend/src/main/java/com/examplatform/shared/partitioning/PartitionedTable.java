package com.examplatform.shared.partitioning;

import java.util.Objects;

/**
 * A range-partitioned, append-only table whose future partitions {@link PartitionMaintenanceJob} keeps
 * created (ARCHITECTURE §5.2). Modules contribute one bean per table they own.
 *
 * @param table  schema-qualified table name, e.g. {@code audit.audit_logs}
 * @param step   partition width
 * @param ahead  number of future partitions to keep in place
 */
public record PartitionedTable(String table, Step step, int ahead) {

    public enum Step {
        DAY("1 day"),
        MONTH("1 month");

        final String interval;

        Step(String interval) {
            this.interval = interval;
        }
    }

    public PartitionedTable {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(step, "step");
        if (!table.matches("[a-z_]+\\.[a-z_]+")) {
            throw new IllegalArgumentException("table must be schema-qualified lower_snake_case: " + table);
        }
        if (ahead < 1) {
            throw new IllegalArgumentException("ahead must be >= 1");
        }
    }
}
