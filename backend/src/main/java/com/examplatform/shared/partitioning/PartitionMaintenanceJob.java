package com.examplatform.shared.partitioning;

import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Creates upcoming partitions for every registered {@link PartitionedTable} (ARCHITECTURE §5.2). Runs daily at
 * 02:10 IST on the leader. The app role has no DDL rights; {@code infra.ensure_range_partitions} is a
 * {@code SECURITY DEFINER} function owned by {@code exam_owner}.
 */
@Component
class PartitionMaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(PartitionMaintenanceJob.class);

    private final JdbcClient jdbc;
    private final List<PartitionedTable> tables;

    PartitionMaintenanceJob(JdbcClient jdbc, List<PartitionedTable> tables) {
        this.jdbc = jdbc;
        this.tables = tables;
    }

    @Scheduled(cron = "0 10 2 * * *", zone = "Asia/Kolkata")
    @SchedulerLock(name = "partition-maintenance", lockAtMostFor = "PT10M")
    void ensurePartitions() {
        for (PartitionedTable table : tables) {
            jdbc.sql("SELECT infra.ensure_range_partitions(CAST(:table AS regclass), CAST(:step AS interval), :ahead)")
                    .param("table", table.table())
                    .param("step", table.step().interval)
                    .param("ahead", table.ahead())
                    .query((rs, n) -> 1)
                    .list();
            // Partitions carry no app grants, so read the statistics view instead of the default partition itself.
            Long stray = jdbc.sql("""
                            SELECT coalesce(sum(n_live_tup), 0) FROM pg_stat_user_tables
                             WHERE schemaname || '.' || relname = :defaultPartition
                            """)
                    .param("defaultPartition", table.table() + "_default")
                    .query(Long.class).single();
            if (stray != null && stray > 0) {
                log.warn("Default partition of {} holds {} rows; partitions are not keeping up", table.table(), stray);
            }
        }
    }
}
