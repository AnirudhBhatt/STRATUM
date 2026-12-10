package com.stratum.event.consume;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

import com.stratum.common.persistence.AssignedIdEntity;

/** One processing outcome of one event by one consumer (Event Monitor history). */
@Entity
@Immutable
@Table(name = "event_log")
public class EventLogEntry extends AssignedIdEntity {

    @Id
    private UUID id;
    @Column(name = "event_id", nullable = false)
    private UUID eventId;
    @Column(name = "event_type", nullable = false)
    private String eventType;
    @Column(nullable = false)
    private String topic;
    @Column(name = "partition_no")
    private Integer partition;
    @Column(name = "offset_no")
    private Long offset;
    @Column(name = "consumer_name", nullable = false)
    private String consumer;
    @Column(name = "transaction_id")
    private UUID transactionId;
    @Column(name = "correlation_id")
    private UUID correlationId;
    @Column(nullable = false)
    private String status;
    @Column(nullable = false)
    private short attempt;
    @Column(name = "error_message")
    private String errorMessage;
    @Column(name = "lag_ms")
    private Integer lagMs;
    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;
    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    protected EventLogEntry() {
    }

    EventLogEntry(UUID id, UUID eventId, String eventType, String topic, Integer partition, Long offset, String consumer,
                  UUID transactionId, UUID correlationId, String status, int attempt, String errorMessage, Integer lagMs,
                  Instant occurredAt, Instant recordedAt) {
        this.id = id;
        this.eventId = eventId;
        this.eventType = eventType;
        this.topic = topic;
        this.partition = partition;
        this.offset = offset;
        this.consumer = consumer;
        this.transactionId = transactionId;
        this.correlationId = correlationId;
        this.status = status;
        this.attempt = (short) attempt;
        this.errorMessage = errorMessage;
        this.lagMs = lagMs;
        this.occurredAt = occurredAt;
        this.recordedAt = recordedAt;
    }

    @Override
    public UUID getId() { return id; }
    public UUID getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getTopic() { return topic; }
    public Integer getPartition() { return partition; }
    public Long getOffset() { return offset; }
    public String getConsumer() { return consumer; }
    public UUID getTransactionId() { return transactionId; }
    public UUID getCorrelationId() { return correlationId; }
    public String getStatus() { return status; }
    public short getAttempt() { return attempt; }
    public String getErrorMessage() { return errorMessage; }
    public Integer getLagMs() { return lagMs; }
    public Instant getOccurredAt() { return occurredAt; }
    public Instant getRecordedAt() { return recordedAt; }
}
