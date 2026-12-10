package com.stratum.orchestration;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import com.stratum.event.EventType;
import com.stratum.event.consume.DeadLetters;
import com.stratum.event.consume.EventContractViolation;
import com.stratum.event.consume.IdempotentConsumer;
import com.stratum.orchestration.simulated.NotificationService;
import com.stratum.transaction.TransactionExecutionService;

/**
 * Notification Service (simulated) reacting to {@code transaction.compensated}: records an "order cancelled"
 * notification. Order confirmations are a Saga step; cancellations are event-driven because they follow the
 * Saga's end rather than being part of it.
 */
@Component
class NotificationEventConsumer {

    static final String CONSUMER = "notification";

    private final IdempotentConsumer consumer;
    private final NotificationService notifications;
    private final TransactionExecutionService transactions;
    private final DeadLetters deadLetters;

    NotificationEventConsumer(IdempotentConsumer consumer, NotificationService notifications,
                              TransactionExecutionService transactions, DeadLetters deadLetters) {
        this.consumer = consumer;
        this.notifications = notifications;
        this.transactions = transactions;
        this.deadLetters = deadLetters;
    }

    @RetryableTopic(
            attempts = "${stratum.kafka.retry.attempts}",
            backoff = @Backoff(delayExpression = "${stratum.kafka.retry.delay-ms}", multiplier = 2.0),
            exclude = EventContractViolation.class,
            retryTopicSuffix = "-notification-retry",
            dltTopicSuffix = "-notification-dlt",
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            numPartitions = "${stratum.kafka.partitions}",
            replicationFactor = "${stratum.kafka.replication-factor}")
    @KafkaListener(topics = EventType.Topics.TRANSACTION_COMPENSATED, groupId = "stratum-notification")
    void onCompensated(ConsumerRecord<String, String> record) {
        consumer.handle(CONSUMER, record, event -> {
            if (event.transactionId() == null) {
                throw new EventContractViolation("transaction.compensated without transactionId");
            }
            var customerId = transactions.snapshot(event.transactionId()).customerId();
            notifications.record(event.transactionId(), customerId, NotificationService.ORDER_CANCELLED);
        });
    }

    @DltHandler
    void onDeadLetter(ConsumerRecord<String, String> record) {
        deadLetters.store(CONSUMER, record);
    }
}
