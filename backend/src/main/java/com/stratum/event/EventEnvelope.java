package com.stratum.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Versioned envelope shared by every STRATUM event. {@code eventId} is the de-duplication key for
 * consumers; {@code transactionId} is also the Kafka message key, so one transaction's events stay ordered.
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        String producer,
        UUID correlationId,
        UUID transactionId,
        T data) {
}
