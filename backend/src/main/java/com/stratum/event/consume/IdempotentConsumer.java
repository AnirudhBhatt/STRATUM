package com.stratum.event.consume;

import java.util.function.Consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Exactly-once <em>effect</em> on top of at-least-once delivery. The processed-event marker, the consumer's side
 * effect and the history entry commit in one database transaction:
 * <ul>
 *   <li>a redelivered event finds its marker and becomes a recorded DUPLICATE with no side effect;</li>
 *   <li>a crash before commit leaves no marker, so the redelivery processes it normally;</li>
 *   <li>a failure rolls back marker and effect together and is rethrown for the retry topics.</li>
 * </ul>
 * The Kafka offset is committed after this returns (ack mode RECORD).
 */
@Service
public class IdempotentConsumer {

    private static final Logger log = LoggerFactory.getLogger(IdempotentConsumer.class);

    private final JdbcTemplate jdbc;
    private final EventLog eventLog;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    IdempotentConsumer(JdbcTemplate jdbc, EventLog eventLog, PlatformTransactionManager txManager, ObjectMapper json) {
        this.jdbc = jdbc;
        this.eventLog = eventLog;
        this.tx = new TransactionTemplate(txManager);
        this.json = json;
    }

    public void handle(String consumer, ConsumerRecord<String, String> record, Consumer<ConsumedEvent> effect) {
        ConsumedEvent event = parse(consumer, record);
        putCorrelation(event);
        try {
            tx.executeWithoutResult(status -> {
                int inserted = jdbc.update(
                        "insert into processed_events (consumer_name, event_id) values (?, ?) on conflict do nothing",
                        consumer, event.eventId());
                if (inserted == 0) {
                    log.info("{} skipped duplicate delivery of {} {}", consumer, event.eventType(), event.eventId());
                    eventLog.record(event, consumer, EventLog.Status.DUPLICATE, null);
                    return;
                }
                effect.accept(event);
                eventLog.record(event, consumer, EventLog.Status.PROCESSED, null);
            });
        } catch (RuntimeException e) {
            eventLog.recordFailure(event, consumer, EventLog.Status.RETRYING, e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        } finally {
            MDC.remove("correlationId");
        }
    }

    /** Parses the envelope; logs and rethrows contract violations so they go to the dead-letter topic. */
    public ConsumedEvent parse(String consumer, ConsumerRecord<String, String> record) {
        try {
            return ConsumedEvent.from(record, json);
        } catch (EventContractViolation e) {
            eventLog.recordUnparsed(ConsumedEvent.headerEventId(record), record.topic(), record.partition(), record.offset(), consumer,
                    EventLog.Status.FAILED, ConsumedEvent.attempt(record), e.getMessage());
            throw e;
        }
    }

    private static void putCorrelation(ConsumedEvent event) {
        if (event.correlationId() != null) {
            MDC.put("correlationId", event.correlationId().toString());
        }
    }
}
