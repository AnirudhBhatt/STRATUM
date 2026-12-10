package com.stratum.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.SagaExecutor;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/**
 * Phase 8 backend: analytics computed from recorded rows, the alert rule engine and its workflow, user
 * administration and the catalogue. The database is shared with other test classes, so counts are asserted
 * as lower bounds or on this test's own rows.
 */
@IntegrationTest
class OperationalIntelligenceTest {

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired SagaExecutor saga;
    @Autowired AlertEngine engine;

    // ---------------------------------------------------------------- analytics

    @Test
    void analyticsAreAggregatesOfRecordedTransactions() throws Exception {
        var ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
        var viewer = users.signIn(mvc, "VIEWER");
        UUID done = create(ops, "CUS-10002", "STR-LMP-07", null);
        UUID compensated = create(ops, "CUS-10002", "STR-KBD-02", "INVENTORY_FAILURE");
        UUID failed = create(ops, "CUS-10007", "STR-LMP-07", null);
        saga.run(done);
        saga.run(compensated);
        saga.run(failed);

        JsonNode overview = read(mvc.perform(get("/api/v1/analytics/overview?window=1h").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        assertThat(overview.get("accepted").asLong()).isGreaterThanOrEqualTo(3);
        assertThat(overview.at("/byStatus/COMPLETED").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(overview.at("/byStatus/COMPENSATED").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(overview.at("/byStatus/FAILED").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(overview.at("/duration/sampleSize").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(overview.at("/duration/p95Ms").isNumber()).isTrue();
        double success = overview.get("successRate").asDouble();
        assertThat(success).isBetween(0.0, 1.0);

        JsonNode series = read(mvc.perform(get("/api/v1/analytics/throughput?window=2h&bucket=15m").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        long accepted = 0;
        for (JsonNode p : series) {
            accepted += p.get("accepted").asLong();
        }
        assertThat(series.size()).isBetween(8, 10);
        assertThat(accepted).isGreaterThanOrEqualTo(3);

        JsonNode latency = read(mvc.perform(get("/api/v1/analytics/latency?window=1h&bucket=5m").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        assertThat(latency.get("bySteps").findValuesAsText("stepType")).contains("CUSTOMER_VALIDATION", "PAYMENT_AUTHORIZATION");

        JsonNode failures = read(mvc.perform(get("/api/v1/analytics/failure-rates?window=1h").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        assertThat(failures.get("byFailure").findValuesAsText("failureCode")).contains("INSUFFICIENT_STOCK", "CUSTOMER_SUSPENDED");
        assertThat(failures.get("failureRate").asDouble()).isGreaterThan(0.0);

        mvc.perform(get("/api/v1/analytics/recovery?window=1h").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attempts").isNumber());
        mvc.perform(get("/api/v1/analytics/throughput?window=7d&bucket=1m").header("Authorization", viewer.bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/analytics/overview?window=30d").header("Authorization", viewer.bearer()))
                .andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- alerts

    @Test
    void failedCompensationRaisesOneCriticalAlertThatResolvesWhenTheUndoFinishes() throws Exception {
        var ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
        var viewer = users.signIn(mvc, "VIEWER");
        UUID id = create(ops, "CUS-10003", "STR-DCK-04", "COMPENSATION_FAILURE");
        saga.run(id);
        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");

        engine.evaluate();
        engine.evaluate();
        String fingerprint = "COMPENSATION_FAILED:" + id;
        assertThat(jdbc.queryForObject("select count(*) from alerts where fingerprint = ?", Integer.class, fingerprint))
                .as("repeated detections refresh one alert").isEqualTo(1);
        UUID alertId = jdbc.queryForObject("select id from alerts where fingerprint = ?", UUID.class, fingerprint);
        JsonNode detail = read(mvc.perform(get("/api/v1/alerts/{id}", alertId).header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        assertThat(detail.at("/alert/severity").asText()).isEqualTo("CRITICAL");
        assertThat(detail.at("/alert/status").asText()).isEqualTo("OPEN");
        assertThat(detail.at("/alert/occurrences").asInt()).isEqualTo(2);
        assertThat(detail.at("/alert/transactionReference").asText()).startsWith("STR-");
        assertThat(detail.at("/alert/description").asText()).contains("PAYMENT_AUTHORIZATION").contains("3 attempts");
        assertThat(detail.at("/alert/investigation").asText()).isNotBlank();
        long version = detail.at("/alert/version").asLong();

        mvc.perform(get("/api/v1/alerts?severity=CRITICAL&status=OPEN").header("Authorization", viewer.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + alertId + "')]").exists());

        changeStatus(viewer, alertId, "ACKNOWLEDGED", null).andExpect(status().isForbidden());
        changeStatus(ops, alertId, "ACKNOWLEDGED", version + 5).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONCURRENT_MODIFICATION"));
        changeStatus(ops, alertId, "ACKNOWLEDGED", version).andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.alert.assigneeId").value(ops.id().toString()));
        changeStatus(ops, alertId, "OPEN", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

        mvc.perform(post("/api/v1/transactions/{id}/retry", id).header("Authorization", ops.bearer()))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(30)).until(() -> "COMPENSATED".equals(statusOf(id)));

        engine.evaluate();
        JsonNode resolved = read(mvc.perform(get("/api/v1/alerts/{id}", alertId).header("Authorization", viewer.bearer()))
                .andExpect(status().isOk()));
        assertThat(resolved.at("/alert/status").asText()).isEqualTo("RESOLVED");
        assertThat(resolved.get("history").findValuesAsText("toStatus")).containsExactly("OPEN", "ACKNOWLEDGED", "RESOLVED");
        assertThat(resolved.get("history").get(2).get("note").asText()).isEqualTo("Condition no longer detected");
        assertThat(resolved.get("allowedTransitions")).isEmpty();
        changeStatus(ops, alertId, "INVESTIGATING", null).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'ALERT_STATUS_CHANGED' and resource_id = ?",
                Integer.class, alertId.toString())).isEqualTo(1);
    }

    @Test
    void openCircuitAndParkedTransactionsRaiseAlerts() throws Exception {
        var ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
        jdbc.update("update service_registry set fault_profile = '{\"mode\":\"DOWN\"}'::jsonb where code = 'INVENTORY'");
        try {
            UUID parked = create(ops, "CUS-10005", "STR-LMP-07", null);
            saga.run(parked);
            assertThat(statusOf(parked)).isEqualTo("PENDING_RECOVERY");
            engine.evaluate();
            JsonNode alert = json.readTree(jdbc.queryForObject(
                    "select evidence::text from alerts where fingerprint = 'TRANSACTIONS_PARKED' and status <> 'RESOLVED'", String.class));
            assertThat(alert.get("references").toString()).contains(
                    jdbc.queryForObject("select reference from transactions where id = ?", String.class, parked));
        } finally {
            jdbc.update("update service_registry set fault_profile = '{\"mode\":\"NORMAL\"}'::jsonb where code = 'INVENTORY'");
            jdbc.update("update transactions set status = 'COMPENSATED', completed_at = now() where status = 'PENDING_RECOVERY'");
        }
        engine.evaluate();
        assertThat(jdbc.queryForObject("select count(*) from alerts where fingerprint = 'TRANSACTIONS_PARKED' and status <> 'RESOLVED'",
                Integer.class)).as("test fixture above cleared the parked rows").isZero();
    }

    // ---------------------------------------------------------------- user administration

    @Test
    void administratorsManageUsersWithoutLockingThemselvesOut() throws Exception {
        var admin = users.signIn(mvc, "ADMINISTRATOR");
        var ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
        String email = "new-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        String create = """
                {"email":"%s","displayName":"New Person","password":"a long enough passphrase","roles":["ANALYST"]}""".formatted(email);

        mvc.perform(post("/api/v1/admin/users").header("Authorization", ops.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(create)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/users").header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(create.replace("a long enough passphrase", "short")))
                .andExpect(status().isBadRequest());
        JsonNode created = read(mvc.perform(post("/api/v1/admin/users").header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(create)).andExpect(status().isCreated()));
        assertThat(created.get("roles").toString()).isEqualTo("[\"ANALYST\"]");
        mvc.perform(post("/api/v1/admin/users").header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(create.replace(email, email.toUpperCase())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_IN_USE"));

        String id = created.get("id").asText();
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"a long enough passphrase\"}".formatted(email))).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/admin/users/{id}", id).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"ANALYST\",\"OPERATIONS_ENGINEER\"],\"enabled\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where user_id = ?::uuid and revoked_at is null",
                Integer.class, id)).as("disabling revokes sessions").isZero();
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"a long enough passphrase\"}".formatted(email))).andExpect(status().isUnauthorized());

        mvc.perform(patch("/api/v1/admin/users/{id}", admin.id()).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELF_LOCKOUT"));
        mvc.perform(patch("/api/v1/admin/users/{id}", admin.id()).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELF_LOCKOUT"));
        mvc.perform(patch("/api/v1/admin/users/{id}", id).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"NO_SUCH_ROLE\"]}"))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/admin/roles").header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[?(@.code == 'VIEWER')].permissions[*]").value(org.hamcrest.Matchers.hasItem("TRANSACTION_READ")));
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where resource_id = ? and action in ('USER_CREATED', 'USER_UPDATED')",
                Integer.class, id)).isEqualTo(2);
    }

    @Test
    void catalogueListsCustomersAndProductsWithStock() throws Exception {
        var viewer = users.signIn(mvc, "VIEWER");
        JsonNode body = read(mvc.perform(get("/api/v1/catalogue").header("Authorization", viewer.bearer())).andExpect(status().isOk()));
        assertThat(body.get("customers").findValuesAsText("ref")).contains("CUS-10001", "CUS-10007");
        JsonNode digital = null;
        for (JsonNode p : body.get("products")) {
            if (p.get("digital").asBoolean()) {
                digital = p;
            } else {
                assertThat(p.get("available").isInt()).isTrue();
            }
        }
        assertThat(digital).isNotNull();
        assertThat(digital.has("available")).as("digital products have no stock figure").isFalse();
    }

    // ---------------------------------------------------------------- helpers

    private ResultActions changeStatus(TestUsers.SignedIn user, UUID alertId, String target, Long version) throws Exception {
        String body = version == null ? "{\"status\":\"%s\",\"note\":\"test\"}".formatted(target)
                : "{\"status\":\"%s\",\"note\":\"test\",\"version\":%d}".formatted(target, version);
        return mvc.perform(patch("/api/v1/alerts/{id}/status", alertId).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private UUID create(TestUsers.SignedIn user, String customerRef, String sku, String scenario) throws Exception {
        String body = """
                {"type":"ORDER_FULFILLMENT","customerRef":"%s","items":[{"sku":"%s","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_visa"}%s}""".formatted(customerRef, sku,
                scenario == null ? "" : ",\"scenario\":\"" + scenario + "\"");
        return UUID.fromString(read(mvc.perform(post("/api/v1/transactions").header("Authorization", user.bearer())
                        .header("Idempotency-Key", "oi-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())).get("id").asText());
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String statusOf(UUID id) {
        return jdbc.queryForObject("select status from transactions where id = ?", String.class, id);
    }
}
