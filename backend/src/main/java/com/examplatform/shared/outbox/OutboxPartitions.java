package com.examplatform.shared.outbox;

import com.examplatform.shared.partitioning.PartitionedTable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Keeps a week of daily outbox partitions ahead (ARCHITECTURE §5.2 partition maintenance). */
@Configuration(proxyBeanMethods = false)
class OutboxPartitions {

    @Bean
    PartitionedTable outboxEventsPartitions() {
        return new PartitionedTable("infra.outbox_events", PartitionedTable.Step.DAY, 7);
    }
}
