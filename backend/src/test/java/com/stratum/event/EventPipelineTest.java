package com.stratum.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.stratum.event.outbox.OutboxWriter;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/**
 * The whole event path with the outbox relay switched on: API → outbox → Kafka → Saga listener → outcome events
 * → analytics and notification consumers, plus duplicate delivery, retry topics, dead letters and relay failures.
 * Everything runs against real PostgreSQL and a real Kafka broker.
 */
@IntegrationTest
@TestPropertySource(properties = "stratum.outbox.relay.enabled=true")
class EventPipelineTest {

    private static final Duration WAIT = Duration.ofSeconds(45);

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired OutboxWriter outbox;
    @Autowired TransactionTemplate tx;

    TestUsers.SignedIn ops;

    @BeforeEach
    void signIn() throws Exception {
        ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
    }

    @Test
    void createdTransactionRunsThroughKafkaAndReachesAnalytics() throws Exception {
        UUID id = create("CUS-10001", "STR-AUD-01", null);

        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(jdbc.queryForList("select distinct status from outbox_events where aggregate_id = ?", String.class, id))
                    .containsExactly("PUBLISHED");
            assertThat(logStatuses(id, "orchestration", "transaction.created")).containsExactly("PROCESSED");
            assertThat(logStatuses(id, "analytics", "transaction.completed")).containsExactly("PROCESSED");
        });
        assertThat(jdbc.queryForObject("select coalesce(sum(completed_count), 0) from analytics_hourly where transaction_type = 'ORDER_FULFILLMENT'",
                Long.class)).isPositive();

        mvc.perform(get("/api/v1/events").param("transactionId", id.toString()).header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.consumer == 'orchestration' && @.eventType == 'transaction.created')]").exists());
    }

    @Test
    void compensatedTransactionTriggersCancellationNotificationOnce() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02", "INVENTORY_FAILURE");

        await().atMost(WAIT).until(() -> "COMPENSATED".equals(statusOf(id)));
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(logStatuses(id, "notification", "transaction.compensated")).containsExactly("PROCESSED");
            assertThat(logStatuses(id, "analytics", "transaction.compensated")).containsExactly("PROCESSED");
        });
        assertThat(cancellations(id)).isEqualTo(1);

        // At-least-once delivery: the same event arrives again. Every consumer must skip it.
        republish(id, "transaction.compensated");
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(logStatuses(id, "notification", "transaction.compensated")).containsExactlyInAnyOrder("PROCESSED", "DUPLICATE");
            assertThat(logStatuses(id, "analytics", "transaction.compensated")).containsExactlyInAnyOrder("PROCESSED", "DUPLICATE");
        });
        assertThat(cancellations(id)).isEqualTo(1);
    }

    @Test
    void administratorCanSimulateDuplicateDeliveryOfAProcessedEvent() throws Exception {
        UUID id = create("CUS-10004", "STR-AUD-01", null);
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
        await().atMost(WAIT).until(() -> logStatuses(id, "analytics", "transaction.completed").contains("PROCESSED"));
        UUID eventId = jdbc.queryForObject("select event_id from event_log where transaction_id = ? and consumer_name = 'analytics' "
                + "and event_type = 'transaction.completed'", UUID.class, id);
        long completedBefore = jdbc.queryForObject("select coalesce(sum(completed_count), 0) from analytics_hourly", Long.class);

        mvc.perform(post("/api/v1/admin/simulation/redeliver/{eventId}", eventId).header("Authorization", ops.bearer()))
                .andExpect(status().isForbidden());   // Administrator only
        TestUsers.SignedIn admin = users.signIn(mvc, "ADMINISTRATOR");
        mvc.perform(post("/api/v1/admin/simulation/redeliver/{eventId}", UUID.randomUUID()).header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/admin/simulation/redeliver/{eventId}", eventId).header("Authorization", admin.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.simulated").value(true));

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(logStatuses(id, "analytics", "transaction.completed")).containsExactlyInAnyOrder("PROCESSED", "DUPLICATE"));
        assertThat(jdbc.queryForObject("select coalesce(sum(completed_count), 0) from analytics_hourly", Long.class))
                .as("no second rollup increment").isEqualTo(completedBefore);
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'EVENT_REDELIVERY_SIMULATED' and resource_id = ?",
                Integer.class, eventId.toString())).isEqualTo(1);
    }

    @Test
    void redeliveredCreatedEventDoesNotRunTheSagaTwice() throws Exception {
        UUID id = create("CUS-10003", "STR-AUD-01", null);
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
        int stepAttempts = jdbc.queryForObject("select sum(attempts) from transaction_steps where transaction_id = ?", Integer.class, id);

        republish(id, "transaction.created");

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(logStatuses(id, "orchestration", "transaction.created")).containsExactlyInAnyOrder("PROCESSED", "DUPLICATE"));
        assertThat(jdbc.queryForObject("select sum(attempts) from transaction_steps where transaction_id = ?", Integer.class, id))
                .isEqualTo(stepAttempts);
        assertThat(jdbc.queryForObject("select count(*) from orders where transaction_id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void malformedMessageIsDeadLetteredWithoutRetries() throws Exception {
        UUID eventId = UUID.randomUUID();
        var record = new ProducerRecord<String, String>(EventType.Topics.TRANSACTION_COMPENSATED, "poison", "{not json");
        record.headers().add("eventId", eventId.toString().getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get(10, TimeUnit.SECONDS);

        await().atMost(WAIT).untilAsserted(() -> assertThat(jdbc.queryForList(
                "select consumer_name from dead_letter_events where event_id = ? and status = 'OPEN'", String.class, eventId))
                .containsExactlyInAnyOrder("analytics", "notification"));
        assertThat(jdbc.queryForList("select distinct attempts from dead_letter_events where event_id = ?", Integer.class, eventId))
                .containsExactly(1);
        assertThat(jdbc.queryForObject("select count(*) from event_log where event_id = ? and status = 'RETRYING'", Integer.class, eventId))
                .isZero();

        // Not an event, so it cannot be replayed; it can only be discarded.
        UUID dlq = deadLetterId(eventId, "notification");
        mvc.perform(post("/api/v1/events/dead-letter/{id}/replay", dlq).header("Authorization", ops.bearer()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void failingConsumerRetriesThenDeadLettersAndCanBeReplayedOrDiscarded() throws Exception {
        // A well-formed event for a transaction that does not exist: analytics accepts it, notification cannot.
        UUID eventId = UUID.randomUUID();
        UUID ghost = UUID.randomUUID();
        sendEnvelope(EventType.Topics.TRANSACTION_COMPENSATED, eventId, ghost, "transaction.compensated");

        await().atMost(WAIT).until(() -> deadLetterStatus(eventId, "notification"), "OPEN"::equals);
        assertThat(jdbc.queryForObject("select count(*) from event_log where event_id = ? and consumer_name = 'notification' and status = 'RETRYING'",
                Integer.class, eventId)).isEqualTo(3);
        assertThat(jdbc.queryForList("select status from event_log where event_id = ? and consumer_name = 'analytics'", String.class, eventId))
                .containsExactly("PROCESSED");

        UUID dlq = deadLetterId(eventId, "notification");
        var entry = jdbc.queryForMap("select original_topic, attempts, error_class from dead_letter_events where id = ?", dlq);
        assertThat(entry.get("original_topic")).isEqualTo(EventType.Topics.TRANSACTION_COMPENSATED);
        assertThat(((Number) entry.get("attempts")).intValue()).isEqualTo(3);
        assertThat(entry.get("error_class")).isEqualTo("com.stratum.common.error.ResourceNotFoundException");
        mvc.perform(get("/api/v1/events/dead-letter").param("status", "OPEN").param("size", "100").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '%s')].consumer".formatted(dlq)).value("notification"));

        // Permission checks: analysts can look but not act; viewers cannot see dead letters at all.
        var analyst = users.signIn(mvc, "ANALYST");
        var viewer = users.signIn(mvc, "VIEWER");
        mvc.perform(post("/api/v1/events/dead-letter/{id}/replay", dlq).header("Authorization", analyst.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/events/dead-letter").header("Authorization", viewer.bearer()))
                .andExpect(status().isForbidden());

        // Replay keeps the eventId: analytics recognises a duplicate, notification fails again and re-opens the entry.
        mvc.perform(post("/api/v1/events/dead-letter/{id}/replay", dlq).header("Authorization", ops.bearer()))
                .andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'DEAD_LETTER_REPLAYED' and resource_id = ?",
                Integer.class, dlq.toString())).isEqualTo(1);
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(jdbc.queryForList("select status from event_log where event_id = ? and consumer_name = 'analytics'", String.class, eventId))
                    .containsExactlyInAnyOrder("PROCESSED", "DUPLICATE");
            assertThat(deadLetterStatus(eventId, "notification")).isEqualTo("OPEN");
            assertThat(jdbc.queryForObject("select count(*) from event_log where event_id = ? and consumer_name = 'notification' and status = 'DEAD_LETTERED'",
                    Integer.class, eventId)).isEqualTo(2);
        });

        mvc.perform(post("/api/v1/events/dead-letter/{id}/discard", dlq).header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Transaction never existed\"}"))
                .andExpect(status().isNoContent());
        assertThat(deadLetterStatus(eventId, "notification")).isEqualTo("DISCARDED");
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'DEAD_LETTER_DISCARDED' and resource_id = ?",
                Integer.class, dlq.toString())).isEqualTo(1);
    }

    @Test
    void publishFailureIsRecordedAndHoldsBackLaterEventsOfTheSameTransaction() throws Exception {
        UUID aggregate = UUID.randomUUID();
        var payload = (ObjectNode) json.createObjectNode().put("eventId", UUID.randomUUID().toString())
                .put("eventType", "test.ordering").set("data", json.createObjectNode());
        // Kafka rejects this topic name, so the first row cannot be published.
        UUID broken = tx.execute(s -> outbox.appendExisting("stratum.invalid topic!", aggregate.toString(), "test.ordering", 1,
                aggregate, payload, Map.of()));
        UUID later = tx.execute(s -> outbox.appendExisting("stratum.test.ordering.v1", aggregate.toString(), "test.ordering", 1,
                aggregate, payload, Map.of()));

        await().atMost(WAIT).untilAsserted(() -> {
            var row = jdbc.queryForMap("select status, attempts, last_error, next_attempt_at from outbox_events where id = ?", broken);
            assertThat(row.get("status")).isEqualTo("PENDING");
            assertThat(((Number) row.get("attempts")).intValue()).isPositive();
            assertThat((String) row.get("last_error")).isNotBlank();
        });
        var laterRow = jdbc.queryForMap("select status, attempts from outbox_events where id = ?", later);
        assertThat(laterRow.get("status")).isEqualTo("PENDING");
        assertThat(((Number) laterRow.get("attempts")).intValue()).isZero();

        mvc.perform(get("/api/v1/events/outbox/summary").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)));
    }

    // ------------------------------------------------------------------------------------------------

    private UUID create(String customerRef, String sku, String scenario) throws Exception {
        String body = """
                {"type":"ORDER_FULFILLMENT","customerRef":"%s","items":[{"sku":"%s","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_visa"}%s}""".formatted(customerRef, sku,
                scenario == null ? "" : ",\"scenario\":\"" + scenario + "\"");
        String response = mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer())
                        .header("Idempotency-Key", "pipe-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }

    /** Sends an already-published event a second time, exactly as the relay sent it. */
    private void republish(UUID transactionId, String eventType) throws Exception {
        var row = jdbc.queryForMap("select topic, message_key, payload::text as payload, id from outbox_events "
                + "where aggregate_id = ? and event_type = ?", transactionId, eventType);
        var record = new ProducerRecord<String, String>((String) row.get("topic"), (String) row.get("message_key"), (String) row.get("payload"));
        record.headers().add("eventId", row.get("id").toString().getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get(10, TimeUnit.SECONDS);
    }

    private void sendEnvelope(String topic, UUID eventId, UUID transactionId, String eventType) throws Exception {
        var envelope = json.createObjectNode()
                .put("eventId", eventId.toString())
                .put("eventType", eventType)
                .put("eventVersion", 1)
                .put("occurredAt", Instant.now().toString())
                .put("producer", "event-pipeline-test")
                .put("correlationId", UUID.randomUUID().toString())
                .put("transactionId", transactionId.toString());
        envelope.set("data", json.createObjectNode().put("durationMs", 0));
        var record = new ProducerRecord<String, String>(topic, transactionId.toString(), envelope.toString());
        record.headers().add("eventId", eventId.toString().getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get(10, TimeUnit.SECONDS);
    }

    private String statusOf(UUID id) {
        return jdbc.queryForObject("select status from transactions where id = ?", String.class, id);
    }

    private List<String> logStatuses(UUID transactionId, String consumer, String eventType) {
        return jdbc.queryForList("select status from event_log where transaction_id = ? and consumer_name = ? and event_type = ?",
                String.class, transactionId, consumer, eventType);
    }

    private int cancellations(UUID id) {
        return jdbc.queryForObject("select count(*) from notifications where transaction_id = ? and template = 'ORDER_CANCELLED'",
                Integer.class, id);
    }

    private String deadLetterStatus(UUID eventId, String consumer) {
        return jdbc.query("select status from dead_letter_events where event_id = ? and consumer_name = ?",
                rs -> rs.next() ? rs.getString(1) : null, eventId, consumer);
    }

    private UUID deadLetterId(UUID eventId, String consumer) {
        return jdbc.queryForObject("select id from dead_letter_events where event_id = ? and consumer_name = ?", UUID.class, eventId, consumer);
    }
}
