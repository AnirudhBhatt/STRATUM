package com.stratum.event.outbox;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ResourceNotFoundException;

/**
 * Test harness for duplicate delivery: publishes an already processed event a second time, unchanged and with its
 * original eventId, so the Event Monitor shows each consumer recording a DUPLICATE with no second side effect.
 * Exposed only when {@code stratum.demo.simulation-enabled} is true (dev profile and the demo compose stack).
 */
@Service
public class Redelivery {

    private final JdbcTemplate jdbc;
    private final OutboxEventRepository repository;
    private final OutboxWriter outbox;
    private final AuditRecorder audit;

    Redelivery(JdbcTemplate jdbc, OutboxEventRepository repository, OutboxWriter outbox, AuditRecorder audit) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.outbox = outbox;
        this.audit = audit;
    }

    /** Queues the redelivery through the outbox; returns the new outbox row id. */
    @Transactional
    public UUID redeliver(UUID eventId, UUID actorId) {
        // event_log is indexed by event id and names the transaction; its outbox rows are indexed by aggregate.
        List<UUID> transactions = jdbc.queryForList(
                "select distinct transaction_id from event_log where event_id = ? and transaction_id is not null", UUID.class, eventId);
        OutboxEvent original = transactions.stream()
                .flatMap(tx -> repository.findByAggregateIdOrderByCreatedAtAsc(tx).stream())
                .filter(o -> o.getStatus() == OutboxEvent.Status.PUBLISHED
                        && eventId.toString().equals(o.getPayload().path("eventId").asText()))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Processed event", eventId));
        Map<String, String> headers = new HashMap<>(original.getHeaders());
        headers.put("redeliveryOf", original.getId().toString());
        UUID row = outbox.appendExisting(original.getTopic(), original.getMessageKey(), original.getEventType(),
                original.getEventVersion(), original.getAggregateId(), original.getPayload(), headers);
        audit.record(actorId, "EVENT_REDELIVERY_SIMULATED", "EVENT", eventId.toString(),
                Map.of("topic", original.getTopic(), "eventType", original.getEventType()));
        return row;
    }
}
