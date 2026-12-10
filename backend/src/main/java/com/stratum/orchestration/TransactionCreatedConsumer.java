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
import com.stratum.event.consume.EventLog;
import com.stratum.event.consume.IdempotentConsumer;

/**
 * Starts the Saga for each {@code transaction.created}. The Saga runs on the listener thread, so the offset is
 * committed only after the Saga finished (or parked itself); listener concurrency is the Saga worker count.
 *
 * <p>No processed-event marker is needed here: the CREATED → VALIDATING claim is the de-duplication. A redelivery
 * finds the transaction already claimed and is recorded as a duplicate.
 */
@Component
class TransactionCreatedConsumer {

    static final String CONSUMER = "orchestration";

    private final SagaExecutor saga;
    private final IdempotentConsumer consumer;
    private final EventLog eventLog;
    private final DeadLetters deadLetters;

    TransactionCreatedConsumer(SagaExecutor saga, IdempotentConsumer consumer, EventLog eventLog, DeadLetters deadLetters) {
        this.saga = saga;
        this.consumer = consumer;
        this.eventLog = eventLog;
        this.deadLetters = deadLetters;
    }

    @RetryableTopic(
            attempts = "${stratum.kafka.retry.attempts}",
            backoff = @Backoff(delayExpression = "${stratum.kafka.retry.delay-ms}", multiplier = 2.0),
            exclude = EventContractViolation.class,
            retryTopicSuffix = "-orchestration-retry",
            dltTopicSuffix = "-orchestration-dlt",
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            numPartitions = "${stratum.kafka.partitions}",
            replicationFactor = "${stratum.kafka.replication-factor}")
    @KafkaListener(topics = EventType.Topics.TRANSACTION_CREATED, groupId = "stratum-orchestration",
            concurrency = "${stratum.orchestration.concurrency}")
    void onCreated(ConsumerRecord<String, String> record) {
        var event = consumer.parse(CONSUMER, record);
        if (event.transactionId() == null) {
            throw new EventContractViolation("transaction.created without transactionId");
        }
        try {
            boolean ran = saga.run(event.transactionId());
            eventLog.record(event, CONSUMER, ran ? EventLog.Status.PROCESSED : EventLog.Status.DUPLICATE, null);
        } catch (RuntimeException e) {
            eventLog.recordFailure(event, CONSUMER, EventLog.Status.RETRYING, e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
    }

    @DltHandler
    void onDeadLetter(ConsumerRecord<String, String> record) {
        deadLetters.store(CONSUMER, record);
    }
}
