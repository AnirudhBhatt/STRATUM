package com.stratum.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.ObjectMapper;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/**
 * Metrics, tracing and the audit API with the real pipeline running (relay on, Kafka consumers on). Tracing is
 * enabled but nothing is exported; the trace ids written to audit rows and outbox headers are what is checked.
 */
@IntegrationTest
@AutoConfigureMetrics
@AutoConfigureTracing
@TestPropertySource(properties = "stratum.outbox.relay.enabled=true")
class ObservabilityTest {

    private static final Duration WAIT = Duration.ofSeconds(45);

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    TestUsers.SignedIn ops;

    @BeforeEach
    void signIn() throws Exception {
        ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
    }

    @Test
    void oneTraceRunsFromTheRequestThroughKafkaToEverySagaStep() throws Exception {
        UUID id = create("CUS-10001", "STR-AUD-01");
        await().atMost(WAIT).until(() -> "COMPLETED".equals(jdbc.queryForObject("select status from transactions where id = ?", String.class, id)));

        String traceId = jdbc.queryForObject("select trace_id from audit_logs where action = 'TRANSACTION_CREATED' and resource_id = ?",
                String.class, id.toString());
        assertThat(traceId).matches("[0-9a-f]{32}");
        assertThat(jdbc.queryForObject("select headers->>'traceparent' from outbox_events where aggregate_id = ? and event_type = 'transaction.created'",
                String.class, id)).contains(traceId);
        // State changes were written by the Kafka listener thread, after the relay published the event.
        List<String> stateChangeTraces = jdbc.queryForList(
                "select distinct trace_id from audit_logs where action = 'TRANSACTION_STATE_CHANGED' and resource_id = ?", String.class, id.toString());
        assertThat(stateChangeTraces).containsExactly(traceId);
    }

    @Test
    void prometheusExposesBusinessAndResilienceMetrics() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02");
        await().atMost(WAIT).until(() -> "COMPLETED".equals(jdbc.queryForObject("select status from transactions where id = ?", String.class, id)));
        await().atMost(WAIT).until(() -> scrape().contains("stratum_events_consumed_total{"));

        String metrics = scrape();
        assertThat(metrics)
                .contains("stratum_transactions_accepted_total{")
                .contains("stratum_transactions_finished_total{")
                .contains("status=\"COMPLETED\"")
                .contains("stratum_transaction_duration_seconds_bucket{")
                .contains("stratum_saga_step_seconds_count{")
                .contains("step=\"PAYMENT_AUTHORIZATION\"")
                .contains("stratum_service_call_seconds_count{")
                .contains("resilience4j_circuitbreaker_state{")
                .contains("stratum_outbox_backlog{")
                .contains("stratum_outbox_lag_seconds_bucket{")
                .contains("http_server_requests_seconds_count{");
    }

    @Test
    void auditTrailCanBeSearchedByAuditorsOnly() throws Exception {
        UUID id = create("CUS-10003", "STR-AUD-01");
        var analyst = users.signIn(mvc, "ANALYST");
        mvc.perform(get("/api/v1/audit-logs").param("resourceType", "TRANSACTION").param("resourceId", id.toString())
                        .param("action", "TRANSACTION_CREATED").header("Authorization", analyst.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].actorId").value(ops.id().toString()))
                .andExpect(jsonPath("$.items[0].actorType").value("USER"))
                .andExpect(jsonPath("$.page.totalItems").value(1));
        mvc.perform(get("/api/v1/audit-logs").param("actorId", ops.id().toString()).param("sort", "occurredAt,asc")
                        .header("Authorization", analyst.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].action").value("LOGIN_SUCCEEDED"));
        mvc.perform(get("/api/v1/audit-logs").param("sort", "ipAddress").header("Authorization", analyst.bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/audit-logs").header("Authorization", ops.bearer())).andExpect(status().isForbidden());
    }

    @Test
    void apiResponsesCarrySecurityHeaders() throws Exception {
        mvc.perform(get("/api/v1/auth/me").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
    }

    private String scrape() throws Exception {
        return mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private UUID create(String customerRef, String sku) throws Exception {
        String body = """
                {"type":"ORDER_FULFILLMENT","customerRef":"%s","items":[{"sku":"%s","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_visa"}}""".formatted(customerRef, sku);
        String response = mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer())
                        .header("Idempotency-Key", "obs-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }
}
