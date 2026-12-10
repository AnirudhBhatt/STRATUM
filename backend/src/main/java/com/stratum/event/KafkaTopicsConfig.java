package com.stratum.event;

import java.util.Arrays;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Declares the event topics so partitions and replication are explicit rather than broker defaults.
 * Six partitions bound the parallelism of each consumer group; events are keyed by transaction id, so one
 * transaction's events always land on one partition, in order.
 */
@Configuration
class KafkaTopicsConfig {

    @Bean
    KafkaAdmin.NewTopics stratumTopics(@Value("${stratum.kafka.partitions}") int partitions,
                                      @Value("${stratum.kafka.replication-factor}") short replicationFactor) {
        return new KafkaAdmin.NewTopics(Arrays.stream(EventType.values())
                .map(type -> TopicBuilder.name(type.topic()).partitions(partitions).replicas(replicationFactor).build())
                .toArray(NewTopic[]::new));
    }
}
