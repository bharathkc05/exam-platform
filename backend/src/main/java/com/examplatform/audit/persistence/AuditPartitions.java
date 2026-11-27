package com.examplatform.audit.persistence;

import com.examplatform.shared.partitioning.PartitionedTable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Keeps two monthly audit partitions ahead (ARCHITECTURE §5.2 partition maintenance). */
@Configuration(proxyBeanMethods = false)
class AuditPartitions {

    @Bean
    PartitionedTable auditLogsPartitions() {
        return new PartitionedTable("audit.audit_logs", PartitionedTable.Step.MONTH, 2);
    }
}
