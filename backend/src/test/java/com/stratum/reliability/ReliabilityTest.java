package com.stratum.reliability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.RecoveryScheduler;
import com.stratum.orchestration.SagaExecutor;
import com.stratum.orchestration.ServiceGateway;
import com.stratum.orchestration.simulated.PermanentServiceException;
import com.stratum.orchestration.simulated.TransientServiceException;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;
import com.stratum.transaction.TransactionExecutionService;

/**
 * Phase 5 against PostgreSQL: fault profiles, circuit breakers, call deadlines, health snapshots, stall detection,
 * automatic and manual recovery. Breaker limits are tightened so a handful of calls can open one.
 */
@IntegrationTest
@TestPropertySource(properties = {
        "stratum.resilience.circuit-breaker.sliding-window-size=4",
        "stratum.resilience.circuit-breaker.minimum-number-of-calls=4",
        "stratum.resilience.circuit-breaker.wait-in-open-state=500ms",
        "stratum.resilience.circuit-breaker.permitted-calls-in-half-open-state=1"})
class ReliabilityTest {

    private static final List<String> SERVICES = List.of("CUSTOMER", "ORDER", "PAYMENT", "INVENTORY", "NOTIFICATION");
    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired SagaExecutor saga;
    @Autowired ServiceGateway gateway;
    @Autowired RecoveryScheduler scheduler;
    @Autowired ServiceHealthMonitor monitor;
    @Autowired TransactionExecutionService execution;

    TestUsers.SignedIn ops;

    @BeforeEach
    void signIn() throws Exception {
        ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
    }

    @AfterEach
    void healServices() {
        jdbc.update("update service_registry set fault_profile = '{\"mode\":\"NORMAL\"}'::jsonb");
        SERVICES.forEach(gateway::resetCircuit);
    }

    // ---------------------------------------------------------------- fault profiles and the gateway

    @Test
    void outageParksTheTransactionAndAutomaticRecoveryCompletesItOnceTheServiceIsBack() throws Exception {
        setFault("PAYMENT", "{\"mode\":\"DOWN\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.faultProfile.mode").value("DOWN"))
                .andExpect(jsonPath("$.simulated").value(true));
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'FAULT_PROFILE_UPDATED' and resource_id = 'PAYMENT'",
                Integer.class)).isPositive();

        UUID id = create("CUS-10001", "STR-AUD-01", null);
        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");
        assertThat(one("select failure_code from transaction_steps where transaction_id = ? and step_type = 'PAYMENT_AUTHORIZATION'", id))
                .isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(jdbc.queryForObject("select count(*) from payment_authorizations where transaction_id = ?", Integer.class, id)).isZero();

        // Still down: the automatic attempt runs, fails, and the transaction is parked again.
        assertThat(scheduler.recoverDue()).isEqualTo(1);
        await().atMost(WAIT).until(() -> outcomes(id).equals(List.of("FAILED")));
        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");

        setFault("PAYMENT", "{\"mode\":\"NORMAL\"}").andExpect(status().isOk());
        gateway.resetCircuit("PAYMENT");
        assertThat(scheduler.recoverDue()).isEqualTo(1);
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
        await().atMost(WAIT).until(() -> outcomes(id).equals(List.of("FAILED", "SUCCEEDED")));
        assertThat(jdbc.queryForList("select action from recovery_attempts where transaction_id = ? order by started_at", String.class, id))
                .containsExactly("RESUME", "RESUME");
        assertThat(jdbc.queryForObject("select recovery_attempts from transactions where id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void circuitOpensAfterRepeatedFailuresFailsFastAndClosesAfterAProbe() throws Exception {
        setFault("ORDER", "{\"mode\":\"DOWN\"}").andExpect(status().isOk());
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> gateway.call("ORDER", Duration.ofSeconds(1), () -> "ok"))
                    .isInstanceOf(TransientServiceException.class).hasFieldOrPropertyWithValue("code", "SERVICE_UNAVAILABLE");
        }
        assertThat(gateway.circuitState("ORDER")).isEqualTo("OPEN");
        assertThatThrownBy(() -> gateway.call("ORDER", Duration.ofSeconds(1), () -> "ok"))
                .hasFieldOrPropertyWithValue("code", "CIRCUIT_OPEN");
        mvc.perform(get("/api/v1/services/ORDER").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.circuitState").value("OPEN"))
                .andExpect(jsonPath("$.status").value("DOWN"));

        setFault("ORDER", "{\"mode\":\"NORMAL\"}").andExpect(status().isOk());
        Thread.sleep(600);   // wait-in-open-state, then one probe is let through
        assertThat(gateway.call("ORDER", Duration.ofSeconds(1), () -> "ok")).isEqualTo("ok");
        assertThat(gateway.circuitState("ORDER")).isEqualTo("CLOSED");
    }

    @Test
    void businessRejectionsDoNotOpenTheCircuit() {
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> gateway.call("PAYMENT", Duration.ofSeconds(1), () -> {
                throw new PermanentServiceException("PAYMENT", "PAYMENT_DECLINED", "declined");
            })).isInstanceOf(PermanentServiceException.class);
        }
        assertThat(gateway.circuitState("PAYMENT")).isEqualTo("CLOSED");
    }

    @Test
    void slowCallsFailAtTheDeadlineAndInjectedErrorsAreTransient() throws Exception {
        setFault("INVENTORY", "{\"mode\":\"DEGRADED\",\"latencyMs\":5000}").andExpect(status().isOk());
        long start = System.nanoTime();
        assertThatThrownBy(() -> gateway.call("INVENTORY", Duration.ofMillis(150), () -> "late"))
                .hasFieldOrPropertyWithValue("code", "TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

        setFault("INVENTORY", "{\"mode\":\"NORMAL\"}").andExpect(status().isOk());
        assertThatThrownBy(() -> gateway.call("INVENTORY", Duration.ofMillis(100), () -> {
            sleep(250);   // the service itself overruns the deadline
            return "late";
        })).hasFieldOrPropertyWithValue("code", "TIMEOUT");

        setFault("INVENTORY", "{\"mode\":\"DEGRADED\",\"errorRate\":1.0}").andExpect(status().isOk());
        assertThatThrownBy(() -> gateway.call("INVENTORY", Duration.ofSeconds(1), () -> "ok"))
                .isInstanceOf(TransientServiceException.class).hasFieldOrPropertyWithValue("code", "SIMULATED_FAULT");
    }

    @Test
    void faultProfilesAreValidatedAndRestricted() throws Exception {
        setFault("PAYMENT", "{\"mode\":\"DEGRADED\",\"errorRate\":1.5}").andExpect(status().isBadRequest());
        setFault("PAYMENT", "{\"mode\":\"SIDEWAYS\"}").andExpect(status().isBadRequest());
        setFault("ORCHESTRATOR", "{\"mode\":\"DOWN\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SERVICE_NOT_SIMULATED"));
        setFault("NOPE", "{\"mode\":\"DOWN\"}").andExpect(status().isNotFound());
        var viewer = users.signIn(mvc, "VIEWER");
        mvc.perform(put("/api/v1/services/PAYMENT/fault-profile").header("Authorization", viewer.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"DOWN\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/services").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(7));
    }

    // ---------------------------------------------------------------- health

    @Test
    void healthSnapshotsComeFromMeasuredCallsAndFeedTheApis() throws Exception {
        monitor.snapshot();   // close whatever window was open
        for (int i = 0; i < 5; i++) {
            gateway.call("CUSTOMER", Duration.ofSeconds(1), () -> "ok");
        }
        setFault("CUSTOMER", "{\"mode\":\"DOWN\"}").andExpect(status().isOk());
        assertThatThrownBy(() -> gateway.call("CUSTOMER", Duration.ofSeconds(1), () -> "ok")).isInstanceOf(TransientServiceException.class);
        monitor.snapshot();

        var row = jdbc.queryForMap("""
                select h.request_count, h.error_count, h.status, h.latency_p95_ms from service_health_records h
                join service_registry s on s.id = h.service_id where s.code = 'CUSTOMER' order by h.window_end desc limit 1""");
        assertThat(row.get("request_count")).isEqualTo(6);
        assertThat(row.get("error_count")).isEqualTo(1);
        assertThat(row.get("status")).isEqualTo("DEGRADED");   // 1 of 6 failed
        assertThat(row.get("latency_p95_ms")).isNotNull();

        mvc.perform(get("/api/v1/services/CUSTOMER/health").param("window", "15m").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[-1].requests").value(6));
        mvc.perform(get("/api/v1/services/CUSTOMER/metrics").param("window", "15m").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[-1].errorRate").value(1.0 / 6));
        mvc.perform(get("/api/v1/services/CUSTOMER/health").param("window", "forever").header("Authorization", ops.bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/services/topology").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes.length()").value(7))
                .andExpect(jsonPath("$.edges.length()").value(6))
                .andExpect(jsonPath("$.nodes[?(@.code == 'CUSTOMER')].status").value("DEGRADED"));
    }

    // ---------------------------------------------------------------- stalls

    @Test
    void stalledTransactionIsParkedAndThenResumedFromWhereItStopped() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02", null);
        execution.claim(id);   // a worker claimed it (VALIDATING) and then died
        UUID fresh = create("CUS-10002", "STR-KBD-02", null);
        execution.claim(fresh);   // still heart-beating
        jdbc.update("update transactions set heartbeat_at = now() - interval '10 minutes' where id = ?", id);

        assertThat(scheduler.detectStalls()).isEqualTo(1);

        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");
        assertThat(one("select failure_code from transactions where id = ?", id)).isEqualTo("STALLED");
        assertThat(statusOf(fresh)).isEqualTo("VALIDATING");

        assertThat(scheduler.recoverDue()).isEqualTo(1);
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where resource_id = ? and details->>'to' = 'VALIDATING'",
                Integer.class, id.toString())).as("resumed into VALIDATING because the customer was never validated").isEqualTo(2);
    }

    @Test
    void stallDuringRecoveryClosesTheLostAttemptSoRecoveryCanStartAgain() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02", null);
        execution.claim(id);
        jdbc.update("update transactions set heartbeat_at = now() - interval '10 minutes' where id = ?", id);
        scheduler.detectStalls();
        // A recovery attempt whose worker vanished.
        jdbc.update("insert into recovery_attempts (id, transaction_id, trigger, action, from_status, outcome) values (?, ?, 'AUTOMATIC', 'RESUME', 'PENDING_RECOVERY', 'STARTED')",
                UUID.randomUUID(), id);
        jdbc.update("update transactions set status = 'PROCESSING', heartbeat_at = now() - interval '10 minutes' where id = ?", id);

        assertThat(scheduler.detectStalls()).isEqualTo(1);
        assertThat(outcomes(id)).containsExactly("FAILED");
        assertThat(scheduler.recoverDue()).isEqualTo(1);
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
    }

    // ---------------------------------------------------------------- manual recovery

    @Test
    void failedCompensationCanOnlyBeFinishedAndRetrySucceedsOnceTheProcessorAnswers() throws Exception {
        UUID id = create("CUS-10003", "STR-DCK-04", "COMPENSATION_FAILURE");
        saga.run(id);
        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");

        recover(id, "RESUME", "try forward").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECOVERY_NOT_ALLOWED"));
        recover(id, "COMPENSATE", "").andExpect(status().isBadRequest());

        // The simulated processor refused the Saga's three void requests; by the recovery attempt it answers again.
        retry(id).andExpect(status().isAccepted()).andExpect(jsonPath("$.action").value("RETRY_STEP"));
        retry(id).andExpect(status().isConflict());   // first attempt still in flight, or already finished
        await().atMost(WAIT).until(() -> "COMPENSATED".equals(statusOf(id)));
        assertThat(one("select status from payment_authorizations where transaction_id = ?", id)).isEqualTo("VOIDED");
        assertThat(one("select status from orders where transaction_id = ?", id)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("select compensation_attempts from transaction_steps where transaction_id = ? and step_type = 'PAYMENT_AUTHORIZATION'",
                Integer.class, id))
                .as("three refused voids, then the recovery run (which may first meet this class's tight open circuit)")
                .isGreaterThan(3);
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'TRANSACTION_RECOVERY_REQUESTED' and resource_id = ?",
                Integer.class, id.toString())).isEqualTo(1);
        mvc.perform(get("/api/v1/transactions/{id}/recovery-attempts", id).header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[-1].action").value("RETRY_STEP"))
                .andExpect(jsonPath("$[-1].outcome").value("SUCCEEDED"));
    }

    @Test
    void pastThePivotOnlyForwardRecoveryIsAllowed() throws Exception {
        UUID id = create("CUS-10004", "STR-AUD-01", null);
        saga.run(id);
        // Test fixture: the confirmation notification failed after payment and stock were secured.
        jdbc.update("update transactions set status = 'PENDING_RECOVERY', completed_at = null, heartbeat_at = null where id = ?", id);
        jdbc.update("update transaction_steps set status = 'FAILED' where transaction_id = ? and step_type = 'NOTIFICATION'", id);

        recover(id, "COMPENSATE", "undo it").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECOVERY_NOT_ALLOWED"));
        recover(id, "RESUME", "notification service fixed").andExpect(status().isAccepted());
        await().atMost(WAIT).until(() -> "COMPLETED".equals(statusOf(id)));
        assertThat(jdbc.queryForObject("select count(*) from notifications where transaction_id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void retryIsRefusedForPermanentFailuresAndFinishedTransactions() throws Exception {
        UUID suspended = create("CUS-10007", "STR-LMP-07", null);
        saga.run(suspended);
        retry(suspended).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PERMANENT_FAILURE"));

        UUID done = create("CUS-10001", "STR-AUD-01", null);
        saga.run(done);
        retry(done).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECOVERY_NOT_ALLOWED"));

        var analyst = users.signIn(mvc, "ANALYST");
        mvc.perform(post("/api/v1/transactions/{id}/retry", done).header("Authorization", analyst.bearer()))
                .andExpect(status().isForbidden());
    }

    @Test
    void automaticRecoveryCompensatesAfterItsResumeBudgetAndThenStops() throws Exception {
        setFault("INVENTORY", "{\"mode\":\"DOWN\"}").andExpect(status().isOk());
        UUID id = create("CUS-10005", "STR-KBD-02", null);
        saga.run(id);
        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");

        for (int i = 0; i < 4; i++) {
            gateway.resetCircuit("INVENTORY");
            assertThat(scheduler.recoverDue()).isEqualTo(1);
            int expected = i + 1;
            await().atMost(WAIT).until(() -> outcomes(id).size() == expected && !outcomes(id).contains("STARTED"));
        }
        assertThat(jdbc.queryForList("select action from recovery_attempts where transaction_id = ? order by started_at", String.class, id))
                .containsExactly("RESUME", "RESUME", "RESUME", "COMPENSATE");
        assertThat(statusOf(id)).isEqualTo("COMPENSATED");
        assertThat(scheduler.recoverDue()).isZero();
    }

    // ---------------------------------------------------------------- retry policies

    @Test
    void retryPoliciesCanBeChangedWithinLimits() throws Exception {
        mvc.perform(put("/api/v1/admin/retry-policies/ORDER").header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttempts\":4,\"initialBackoffMs\":100,\"backoffMultiplier\":1.5,\"maxBackoffMs\":1000,\"timeoutMs\":1200}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxAttempts").value(4));
        assertThat(jdbc.queryForObject("select max_attempts from retry_policies where service_code = 'ORDER'", Integer.class)).isEqualTo(4);
        mvc.perform(put("/api/v1/admin/retry-policies/ORDER").header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttempts\":4,\"initialBackoffMs\":500,\"backoffMultiplier\":1.5,\"maxBackoffMs\":100,\"timeoutMs\":1200}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/retry-policies/ORDER").header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttempts\":40,\"initialBackoffMs\":100,\"backoffMultiplier\":1.5,\"maxBackoffMs\":1000,\"timeoutMs\":1200}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/retry-policies/ORDER").header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttempts\":3,\"initialBackoffMs\":200,\"backoffMultiplier\":2.0,\"maxBackoffMs\":2000,\"timeoutMs\":1500}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'RETRY_POLICY_UPDATED'", Integer.class)).isEqualTo(2);
    }

    // ---------------------------------------------------------------- helpers

    private org.springframework.test.web.servlet.ResultActions setFault(String code, String body) throws Exception {
        return mvc.perform(put("/api/v1/services/{code}/fault-profile", code).header("Authorization", ops.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private org.springframework.test.web.servlet.ResultActions retry(UUID id) throws Exception {
        return mvc.perform(post("/api/v1/transactions/{id}/retry", id).header("Authorization", ops.bearer()));
    }

    private org.springframework.test.web.servlet.ResultActions recover(UUID id, String action, String reason) throws Exception {
        return mvc.perform(post("/api/v1/transactions/{id}/recover", id).header("Authorization", ops.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("action", action).put("reason", reason).toString()));
    }

    private UUID create(String customerRef, String sku, String scenario) throws Exception {
        String body = """
                {"type":"ORDER_FULFILLMENT","customerRef":"%s","items":[{"sku":"%s","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_visa"}%s}""".formatted(customerRef, sku,
                scenario == null ? "" : ",\"scenario\":\"" + scenario + "\"");
        String response = mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer())
                        .header("Idempotency-Key", "rel-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }

    private List<String> outcomes(UUID id) {
        return jdbc.queryForList("select outcome from recovery_attempts where transaction_id = ? order by started_at, id", String.class, id);
    }

    private String statusOf(UUID id) {
        return one("select status from transactions where id = ?", id);
    }

    private String one(String sql, UUID id) {
        return jdbc.queryForObject(sql, String.class, id);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
