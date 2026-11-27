package com.examplatform.shared.messaging;

import com.examplatform.shared.events.Topics;
import java.time.Duration;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Declares the P1 topics with the partition counts and retention of ARCHITECTURE §5.4. The broker has
 * {@code auto.create.topics.enable=false}; topics exist only because they are declared here.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaTopicsConfig {

    /**
     * @param replicationFactor 1 in dev, 3 in production
     * @param minInsyncReplicas 1 in dev, 2 in production
     */
    @ConfigurationProperties("app.kafka")
    public record TopicProperties(
            @DefaultValue("1") short replicationFactor,
            @DefaultValue("1") int minInsyncReplicas) {
    }

    private final TopicProperties props;

    KafkaTopicsConfig(TopicProperties props) {
        this.props = props;
    }

    @Bean
    KafkaAdmin.NewTopics p1Topics() {
        return new KafkaAdmin.NewTopics(
                topic(Topics.EXAM_LIFECYCLE, 3, Duration.ofDays(30)),
                topic(Topics.ATTEMPT_LIFECYCLE, 12, Duration.ofDays(7)),
                topic(Topics.TELEMETRY_FLAGGED, 12, Duration.ofDays(7)),
                topic(Topics.REVIEW_LIFECYCLE, 6, Duration.ofDays(30)),
                topic(Topics.AUDIT_TRAIL, 1, Duration.ofDays(30)),
                topic(Topics.PRIVACY_ERASURE, 3, Duration.ofDays(30)));
    }

    private NewTopic topic(String name, int partitions, Duration retention) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(props.replicationFactor())
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retention.toMillis()))
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, Integer.toString(props.minInsyncReplicas()))
                .build();
    }
}
