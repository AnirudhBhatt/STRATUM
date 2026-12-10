package com.stratum.event.consume;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import com.stratum.common.observability.AfterCommit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.common.id.Ids;

/** Writes the per-consumer processing history shown on the Event Monitor. */
@Service
public class EventLog {

    public enum Status { PROCESSED, DUPLICATE, RETRYING, FAILED, DEAD_LETTERED }

    private final EventLogRepository repository;
    private final Clock clock;
    private final MeterRegistry meters;

    EventLog(EventLogRepository repository, Clock clock, MeterRegistry meters) {
        this.repository = repository;
        this.clock = clock;
        this.meters = meters;
    }

    /** Joins the consumer's transaction, so a PROCESSED entry exists only if the side effect committed. */
    @Transactional
    public void record(ConsumedEvent event, String consumer, Status status, String error) {
        Instant now = clock.instant();
        Integer lag = event.occurredAt() == null ? null
                : (int) Math.min(Integer.MAX_VALUE, Math.max(0, Duration.between(event.occurredAt(), now).toMillis()));
        repository.save(new EventLogEntry(Ids.uuidV7(), event.eventId(), event.eventType(), event.topic(), event.partition(),
                event.offset(), consumer, event.transactionId(), event.correlationId(), status.name(), event.attempt(),
                truncate(error), lag, event.occurredAt() == null ? now : event.occurredAt(), now));
        count(consumer, event.eventType(), status);
    }

    /** Failure entries must survive the rollback of the transaction that failed. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(ConsumedEvent event, String consumer, Status status, String error) {
        record(event, consumer, status, error);
    }

    /** For messages that could not even be parsed. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordUnparsed(UUID eventId, String topic, int partition, long offset, String consumer, Status status,
                               int attempt, String error) {
        Instant now = clock.instant();
        repository.save(new EventLogEntry(Ids.uuidV7(), eventId, "unknown", topic, partition, offset, consumer, null, null,
                status.name(), attempt, truncate(error), null, now, now));
        count(consumer, "unknown", status);
    }

    /** {@code stratum.events.consumed{consumer,event_type,status}}, counted once the entry is committed. */
    private void count(String consumer, String eventType, Status status) {
        AfterCommit.run(() -> Counter.builder("stratum.events.consumed").tag("consumer", consumer)
                .tag("event_type", eventType).tag("status", status.name())
                .description("Event deliveries by outcome").register(meters).increment());
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
