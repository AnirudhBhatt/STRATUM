package com.stratum.analytics;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import com.stratum.event.EventType;
import com.stratum.event.consume.ConsumedEvent;
import com.stratum.event.consume.DeadLetters;
import com.stratum.event.consume.EventContractViolation;
import com.stratum.event.consume.IdempotentConsumer;

/**
 * Analytics Service: folds outcome events into hourly rollups. Counting is not idempotent by nature (a replay
 * would add twice), which is exactly why it goes through the processed-event marker.
 */
@Component
class AnalyticsRollupConsumer {

    static final String CONSUMER = "analytics";

    private final IdempotentConsumer consumer;
    private final JdbcTemplate jdbc;
    private final DeadLetters deadLetters;

    AnalyticsRollupConsumer(IdempotentConsumer consumer, JdbcTemplate jdbc, DeadLetters deadLetters) {
        this.consumer = consumer;
        this.jdbc = jdbc;
        this.deadLetters = deadLetters;
    }

    @RetryableTopic(
            attempts = "${stratum.kafka.retry.attempts}",
            backoff = @Backoff(delayExpression = "${stratum.kafka.retry.delay-ms}", multiplier = 2.0),
            exclude = EventContractViolation.class,
            retryTopicSuffix = "-analytics-retry",
            dltTopicSuffix = "-analytics-dlt",
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            numPartitions = "${stratum.kafka.partitions}",
            replicationFactor = "${stratum.kafka.replication-factor}")
    @KafkaListener(groupId = "stratum-analytics", topics = {
            EventType.Topics.TRANSACTION_COMPLETED, EventType.Topics.TRANSACTION_FAILED, EventType.Topics.TRANSACTION_COMPENSATED})
    void onOutcome(ConsumerRecord<String, String> record) {
        consumer.handle(CONSUMER, record, this::fold);
    }

    private void fold(ConsumedEvent event) {
        if (event.occurredAt() == null) {
            throw new EventContractViolation(event.eventType() + " without occurredAt");
        }
        Instant bucket = event.occurredAt().truncatedTo(ChronoUnit.HOURS);
        var data = event.data();
        switch (event.eventType()) {
            case "transaction.completed" -> upsert(bucket, requiredText(data, "type"),
                    1, 0, 0, data.path("durationMs").asLong(), data.path("retryCount").asInt());
            case "transaction.failed" -> upsert(bucket, "ALL", 0, 1, 0, 0, 0);
            case "transaction.compensated" -> upsert(bucket, "ALL", 0, 0, 1, data.path("durationMs").asLong(), 0);
            default -> throw new EventContractViolation("Unexpected event type " + event.eventType());
        }
    }

    private void upsert(Instant bucket, String type, int completed, int failed, int compensated, long durationMs, int retries) {
        jdbc.update("""
                        insert into analytics_hourly (bucket_start, transaction_type, completed_count, failed_count,
                                                      compensated_count, total_duration_ms, retry_count)
                        values (?, ?, ?, ?, ?, ?, ?)
                        on conflict (bucket_start, transaction_type) do update set
                            completed_count = analytics_hourly.completed_count + excluded.completed_count,
                            failed_count = analytics_hourly.failed_count + excluded.failed_count,
                            compensated_count = analytics_hourly.compensated_count + excluded.compensated_count,
                            total_duration_ms = analytics_hourly.total_duration_ms + excluded.total_duration_ms,
                            retry_count = analytics_hourly.retry_count + excluded.retry_count""",
                Timestamp.from(bucket), type, completed, failed, compensated, durationMs, retries);
    }

    private static String requiredText(com.fasterxml.jackson.databind.JsonNode data, String field) {
        if (!data.hasNonNull(field)) {
            throw new EventContractViolation("Missing field data." + field);
        }
        return data.get(field).asText();
    }

    @DltHandler
    void onDeadLetter(ConsumerRecord<String, String> record) {
        deadLetters.store(CONSUMER, record);
    }
}
