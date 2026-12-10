package com.stratum.event.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;

public final class EventViews {

    private EventViews() {
    }

    public record Processing(UUID id, UUID eventId, String eventType, String topic, Integer partition, Long offset,
                             String consumer, UUID transactionId, UUID correlationId, String status, int attempt,
                             String error, Integer lagMs, Instant occurredAt, Instant recordedAt) {
    }

    public record Detail(UUID eventId, String eventType, String topic, String publishStatus, int publishAttempts,
                         Instant createdAt, Instant publishedAt, JsonNode envelope, List<Processing> processing) {
    }

    public record DeadLetter(UUID id, UUID eventId, String originalTopic, String consumer, String errorClass,
                             String errorMessage, int attempts, String status, Instant deadLetteredAt,
                             Instant resolvedAt, JsonNode payload) {
    }

    public record OutboxSummary(long pending, long failed, long publishedLastHour, Long oldestPendingAgeMs,
                                String oldestFailureReason) {
    }
}
