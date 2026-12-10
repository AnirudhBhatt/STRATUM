package com.stratum.event.consume;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.common.error.StratumException;
import com.stratum.common.id.Ids;
import com.stratum.event.outbox.OutboxWriter;

/** Stores dead-lettered messages and lets operators replay or discard them. Both actions are audited. */
@Service
public class DeadLetters {

    private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);

    private final JdbcTemplate jdbc;
    private final DeadLetterRepository repository;
    private final EventLog eventLog;
    private final OutboxWriter outbox;
    private final AuditRecorder audit;
    private final ObjectMapper json;
    private final Clock clock;

    DeadLetters(JdbcTemplate jdbc, DeadLetterRepository repository, EventLog eventLog, OutboxWriter outbox,
                AuditRecorder audit, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.eventLog = eventLog;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    /** Called from a consumer's DLT handler. Re-dead-lettering the same event re-opens its entry. */
    @Transactional
    public void store(String consumer, ConsumerRecord<String, String> record) {
        JsonNode payload = readPayload(record.value());
        UUID eventId = eventIdOf(record, payload);
        // Retry-topic forwarding uses the kafka_original-* and kafka_exception-* headers (not the kafka_dlt-* ones).
        // The attempts header is the number the next delivery would have had, so the deliveries made are one fewer.
        String originalTopic = header(record, KafkaHeaders.ORIGINAL_TOPIC, record.topic());
        String errorClass = header(record, KafkaHeaders.EXCEPTION_CAUSE_FQCN, header(record, KafkaHeaders.EXCEPTION_FQCN, "unknown"));
        String errorMessage = header(record, KafkaHeaders.EXCEPTION_MESSAGE, null);
        int attempts = Math.max(1, ConsumedEvent.attempt(record) - 1);

        jdbc.update("""
                        insert into dead_letter_events (id, event_id, original_topic, consumer_name, message_key, payload,
                                                        error_class, error_message, attempts, status, dead_lettered_at)
                        values (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, 'OPEN', ?)
                        on conflict (event_id, consumer_name) do update
                           set status = 'OPEN', attempts = excluded.attempts, error_class = excluded.error_class,
                               error_message = excluded.error_message, dead_lettered_at = excluded.dead_lettered_at,
                               resolved_at = null, resolved_by = null""",
                Ids.uuidV7(), eventId, originalTopic, consumer, record.key(), payload.toString(),
                truncate(errorClass, 255), truncate(errorMessage, 1000), attempts, Timestamp.from(clock.instant()));
        eventLog.recordUnparsed(eventId, originalTopic, record.partition(), record.offset(), consumer,
                EventLog.Status.DEAD_LETTERED, attempts, errorClass + ": " + errorMessage);
        log.error("{} dead-lettered event {} from {}: {}", consumer, eventId, originalTopic, errorMessage);
    }

    /**
     * Publishes the original message again through the outbox. Its eventId is unchanged: consumers that already
     * processed it skip it as a duplicate, and the consumer that failed gets another chance.
     */
    @Transactional
    public void replay(UUID id, UUID actorId) {
        DeadLetterEvent dlq = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Dead letter", id));
        if (!dlq.getPayload().isObject() || !dlq.getPayload().has("eventType")) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, "This message is not a valid event and cannot be replayed; discard it");
        }
        dlq.resolve(DeadLetterEvent.Status.REPLAYED, actorId, clock.instant());
        JsonNode envelope = dlq.getPayload();
        UUID aggregate = envelope.hasNonNull("transactionId") ? UUID.fromString(envelope.get("transactionId").asText()) : dlq.getEventId();
        outbox.appendExisting(dlq.getOriginalTopic(), dlq.getMessageKey() != null ? dlq.getMessageKey() : aggregate.toString(),
                envelope.get("eventType").asText(), envelope.path("eventVersion").asInt(1), aggregate, envelope,
                Map.of("eventId", dlq.getEventId().toString(), "eventType", envelope.get("eventType").asText(),
                        "correlationId", envelope.path("correlationId").asText(""), "replayOf", dlq.getId().toString()));
        audit.record(actorId, "DEAD_LETTER_REPLAYED", "DEAD_LETTER", id.toString(),
                Map.of("eventId", dlq.getEventId().toString(), "consumer", dlq.getConsumer(), "topic", dlq.getOriginalTopic()));
    }

    @Transactional
    public void discard(UUID id, String reason, UUID actorId) {
        DeadLetterEvent dlq = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Dead letter", id));
        dlq.resolve(DeadLetterEvent.Status.DISCARDED, actorId, clock.instant());
        audit.record(actorId, "DEAD_LETTER_DISCARDED", "DEAD_LETTER", id.toString(),
                Map.of("eventId", dlq.getEventId().toString(), "consumer", dlq.getConsumer(), "reason", reason));
    }

    @Transactional(readOnly = true)
    public Page<DeadLetterEvent> list(DeadLetterEvent.Status status, Pageable pageable) {
        return status == null ? repository.findAll(pageable) : repository.findByStatus(status, pageable);
    }

    private JsonNode readPayload(String value) {
        try {
            JsonNode node = json.readTree(value);
            return node == null ? TextNode.valueOf("") : node;
        } catch (Exception e) {
            return TextNode.valueOf(value == null ? "" : truncate(value, 10_000));   // keep unparseable payloads as text
        }
    }

    private static UUID eventIdOf(ConsumerRecord<String, String> record, JsonNode payload) {
        String fromHeader = header(record, "eventId", null);
        String candidate = fromHeader != null ? fromHeader : payload.path("eventId").asText(null);
        try {
            return candidate != null ? UUID.fromString(candidate) : UUID.nameUUIDFromBytes(
                    (record.topic() + record.partition() + record.offset()).getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return UUID.nameUUIDFromBytes(candidate.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name, String fallback) {
        Header h = record.headers().lastHeader(name);
        return h == null ? fallback : new String(h.value(), StandardCharsets.UTF_8);
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
