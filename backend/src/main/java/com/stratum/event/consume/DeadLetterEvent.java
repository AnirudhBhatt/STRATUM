package com.stratum.event.consume;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

/** A message a consumer gave up on. Kept for inspection until an operator replays or discards it. */
@Entity
@Table(name = "dead_letter_events")
public class DeadLetterEvent {

    public enum Status { OPEN, REPLAYED, DISCARDED }

    @Id
    private UUID id;
    @Column(name = "event_id", nullable = false)
    private UUID eventId;
    @Column(name = "original_topic", nullable = false)
    private String originalTopic;
    @Column(name = "consumer_name", nullable = false)
    private String consumer;
    @Column(name = "message_key")
    private String messageKey;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private JsonNode payload;
    @Column(name = "error_class", nullable = false)
    private String errorClass;
    @Column(name = "error_message")
    private String errorMessage;
    @Column(nullable = false)
    private short attempts;
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false)
    private Status status;
    @Column(name = "dead_lettered_at", nullable = false)
    private Instant deadLetteredAt;
    @Column(name = "resolved_at")
    private Instant resolvedAt;
    @Column(name = "resolved_by")
    private UUID resolvedBy;

    protected DeadLetterEvent() {
    }

    void resolve(Status outcome, UUID actor, Instant now) {
        if (status != Status.OPEN) {
            throw new StratumException(ErrorCode.ILLEGAL_STATE_TRANSITION, "Dead letter is already " + status);
        }
        status = outcome;
        resolvedBy = actor;
        resolvedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getEventId() { return eventId; }
    public String getOriginalTopic() { return originalTopic; }
    public String getConsumer() { return consumer; }
    public String getMessageKey() { return messageKey; }
    public JsonNode getPayload() { return payload; }
    public String getErrorClass() { return errorClass; }
    public String getErrorMessage() { return errorMessage; }
    public short getAttempts() { return attempts; }
    public Status getStatus() { return status; }
    public Instant getDeadLetteredAt() { return deadLetteredAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public UUID getResolvedBy() { return resolvedBy; }
}
