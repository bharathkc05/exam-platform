package com.examplatform.delivery.persistence;

import com.examplatform.shared.partitioning.PartitionedTable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Keeps two monthly answer-revision partitions ahead (ARCHITECTURE §5.2 partition maintenance). */
@Configuration(proxyBeanMethods = false)
class DeliveryPartitions {

    @Bean
    PartitionedTable answerRevisionsPartitions() {
        return new PartitionedTable("delivery.answer_revisions", PartitionedTable.Step.MONTH, 2);
    }
}
