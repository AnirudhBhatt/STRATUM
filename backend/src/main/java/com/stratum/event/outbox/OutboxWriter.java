package com.stratum.event.outbox;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.common.id.Ids;
import com.stratum.common.web.CorrelationIdFilter;
import com.stratum.event.EventEnvelope;
import com.stratum.event.EventType;

/**
 * Appends events to the transactional outbox. {@link Propagation#MANDATORY} makes it impossible to
 * write an event outside the business transaction it belongs to, which is the whole point of the pattern:
 * the state change and the event commit atomically, and the relay publishes only committed events.
 */
@Service
public class OutboxWriter {

    static final String PRODUCER = "stratum";

    private final OutboxEventRepository repository;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final OutboxTraceContext traceContext;

    OutboxWriter(OutboxEventRepository repository, Clock clock, ObjectMapper objectMapper, OutboxTraceContext traceContext) {
        this.traceContext = traceContext;
        this.repository = repository;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> EventEnvelope<T> append(EventType type, UUID transactionId, UUID correlationId, T data) {
        var now = clock.instant();
        var envelope = new EventEnvelope<>(Ids.uuidV7(), type.eventName(), type.version(), now, PRODUCER,
                correlationId, transactionId, data);
        Map<String, String> headers = new java.util.HashMap<>(Map.of(
                "eventId", envelope.eventId().toString(),
                "eventType", type.eventName(),
                "correlationId", correlationId.toString()));
        traceContext.addTo(headers);
        repository.save(new OutboxEvent(envelope.eventId(), "Transaction", transactionId, type.eventName(),
                (short) type.version(), type.topic(), transactionId.toString(), objectMapper.valueToTree(envelope), headers, now));
        return envelope;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> EventEnvelope<T> append(EventType type, UUID transactionId, T data) {
        return append(type, transactionId, CorrelationIdFilter.current(), data);
    }

    /**
     * Re-queues an already-serialized event unchanged (dead-letter replay). The envelope keeps its original
     * eventId, so consumers that did process it will recognise the replay as a duplicate.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID appendExisting(String topic, String messageKey, String eventType, int eventVersion, UUID aggregateId,
                               JsonNode envelope, Map<String, String> headers) {
        UUID rowId = Ids.uuidV7();
        repository.save(new OutboxEvent(rowId, "Transaction", aggregateId, eventType, (short) eventVersion, topic,
                messageKey, envelope, headers, clock.instant()));
        return rowId;
    }

    @Transactional(readOnly = true)
    public List<OutboxEvent> eventsFor(UUID transactionId) {
        return repository.findByAggregateIdOrderByCreatedAtAsc(transactionId);
    }
}
