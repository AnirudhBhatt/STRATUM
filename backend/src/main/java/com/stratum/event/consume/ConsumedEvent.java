package com.stratum.event.consume;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.retrytopic.RetryTopicHeaders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** A received event: the parsed envelope plus where it came from. */
public record ConsumedEvent(
        UUID eventId, String eventType, UUID transactionId, UUID correlationId, Instant occurredAt, JsonNode data,
        String topic, int partition, long offset, int attempt) {

    /** Parses and validates the envelope. Anything malformed is a contract violation and is never retried. */
    public static ConsumedEvent from(ConsumerRecord<String, String> record, ObjectMapper json) {
        JsonNode root;
        try {
            root = json.readTree(record.value());
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new EventContractViolation("Payload is not JSON");
        }
        if (root == null || !root.hasNonNull("eventId") || !root.hasNonNull("eventType") || !root.has("data")) {
            throw new EventContractViolation("Envelope is missing eventId, eventType or data");
        }
        try {
            return new ConsumedEvent(
                    UUID.fromString(root.get("eventId").asText()),
                    root.get("eventType").asText(),
                    root.hasNonNull("transactionId") ? UUID.fromString(root.get("transactionId").asText()) : null,
                    root.hasNonNull("correlationId") ? UUID.fromString(root.get("correlationId").asText()) : null,
                    root.hasNonNull("occurredAt") ? Instant.parse(root.get("occurredAt").asText()) : null,
                    root.get("data"),
                    record.topic(), record.partition(), record.offset(), attempt(record));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw new EventContractViolation("Envelope field has an invalid format: " + e.getMessage());
        }
    }

    /** eventId from the Kafka header, readable even when the body is not; a fixed placeholder otherwise. */
    static UUID headerEventId(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader("eventId");
        try {
            return header == null ? new UUID(0, 0) : UUID.fromString(new String(header.value(), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return new UUID(0, 0);
        }
    }

    /** Delivery attempt from Spring Kafka's retry-topic header (1 on the main topic). */
    static int attempt(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(RetryTopicHeaders.DEFAULT_HEADER_ATTEMPTS);
        if (header == null) {
            return 1;
        }
        byte[] value = header.value();
        return value.length == Integer.BYTES ? ByteBuffer.wrap(value).getInt()
                : Integer.parseInt(new String(value, StandardCharsets.UTF_8).trim());
    }
}
