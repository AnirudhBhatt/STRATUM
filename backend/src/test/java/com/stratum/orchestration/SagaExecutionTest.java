package com.stratum.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/**
 * End-to-end Saga behaviour against PostgreSQL: the transaction is created through the API, then executed
 * synchronously so every assertion sees a finished Saga.
 */
@IntegrationTest
class SagaExecutionTest {

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired SagaExecutor saga;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    TestUsers.SignedIn ops;

    @BeforeEach
    void signIn() throws Exception {
        ops = users.signIn(mvc, "OPERATIONS_ENGINEER");
    }

    @Test
    void successfulTransactionRunsEveryStepAndEmitsEventsInOrder() throws Exception {
        UUID id = create("CUS-10001", "STR-AUD-01", 1, null);

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("COMPLETED");
        assertThat(stepStatuses(id)).containsExactly("SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "SUCCEEDED");
        assertThat(one("select status from orders where transaction_id = ?", id)).isEqualTo("PLACED");
        assertThat(one("select status from payment_authorizations where transaction_id = ?", id)).isEqualTo("AUTHORIZED");
        assertThat(one("select status from inventory_reservations where transaction_id = ?", id)).isEqualTo("RESERVED");
        assertThat(one("select template from notifications where transaction_id = ?", id)).isEqualTo("ORDER_CONFIRMED");
        assertThat(events(id)).containsExactly("transaction.created", "transaction.validated", "payment.authorized",
                "inventory.reserved", "transaction.completed");
        assertThat(jdbc.queryForObject("select completed_at is not null and heartbeat_at is null from transactions where id = ?",
                Boolean.class, id)).isTrue();
    }

    @Test
    void inventoryFailureAfterPaymentCompensatesPaymentThenOrder() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02", 1, "INVENTORY_FAILURE");

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("COMPENSATED");
        assertThat(stepStatuses(id)).containsExactly("SUCCEEDED", "COMPENSATED", "COMPENSATED", "FAILED", "PENDING");
        assertThat(one("select status from payment_authorizations where transaction_id = ?", id)).isEqualTo("VOIDED");
        assertThat(one("select status from orders where transaction_id = ?", id)).isEqualTo("CANCELLED");
        assertThat(one("select failure_code from transactions where id = ?", id)).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(one("select failure_class from transactions where id = ?", id)).isEqualTo("PERMANENT");
        assertThat(events(id)).endsWith("transaction.failed", "transaction.compensated");
        // Reverse order: payment voided before the order was cancelled.
        assertThat(jdbc.queryForObject("""
                select (select compensated_at from transaction_steps where transaction_id = ? and step_type = 'PAYMENT_AUTHORIZATION')
                     < (select compensated_at from transaction_steps where transaction_id = ? and step_type = 'ORDER_CREATION')""",
                Boolean.class, id, id)).isTrue();
    }

    @Test
    void failedCompensationParksTransactionAndStopsTheUndoChain() throws Exception {
        UUID id = create("CUS-10003", "STR-DCK-04", 1, "COMPENSATION_FAILURE");

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");
        assertThat(stepStatuses(id)).containsExactly("SUCCEEDED", "SUCCEEDED", "COMPENSATION_FAILED", "FAILED", "PENDING");
        assertThat(one("select status from payment_authorizations where transaction_id = ?", id)).isEqualTo("AUTHORIZED");
        assertThat(one("select status from orders where transaction_id = ?", id))
                .as("order must not be cancelled while its payment is still authorized").isEqualTo("PLACED");
        assertThat(one("select failure_code from transactions where id = ?", id)).isEqualTo("COMPENSATION_FAILED");
        assertThat(jdbc.queryForObject("select compensation_attempts from transaction_steps where transaction_id = ? and step_type = 'PAYMENT_AUTHORIZATION'",
                Integer.class, id)).isEqualTo(3);
    }

    @Test
    void validationFailureFailsWithoutSideEffects() throws Exception {
        UUID suspended = create("CUS-10007", "STR-LMP-07", 1, null);
        UUID overLimit = create("CUS-10008", "STR-DSP-03", 1, null);

        saga.run(suspended);
        saga.run(overLimit);

        assertThat(statusOf(suspended)).isEqualTo("FAILED");
        assertThat(one("select failure_code from transactions where id = ?", suspended)).isEqualTo("CUSTOMER_SUSPENDED");
        assertThat(one("select failure_code from transactions where id = ?", overLimit)).isEqualTo("CREDIT_LIMIT_EXCEEDED");
        assertThat(jdbc.queryForObject("select count(*) from orders where transaction_id in (?, ?)", Integer.class, suspended, overLimit))
                .isZero();
    }

    @Test
    void declinedPaymentCancelsTheOrderOnly() throws Exception {
        UUID id = create("CUS-10004", "STR-LMP-07", 1, "PAYMENT_DECLINED");

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("COMPENSATED");
        assertThat(stepStatuses(id)).containsExactly("SUCCEEDED", "COMPENSATED", "FAILED", "PENDING", "PENDING");
        assertThat(jdbc.queryForObject("select count(*) from payment_authorizations where transaction_id = ?", Integer.class, id)).isZero();
    }

    @Test
    void transientFailuresAreRetriedWithBackoffAndThenSucceed() throws Exception {
        UUID id = create("CUS-10005", "STR-CAM-05", 1, "TRANSIENT_INVENTORY_OUTAGE");

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select attempts from transaction_steps where transaction_id = ? and step_type = 'INVENTORY_RESERVATION'",
                Integer.class, id)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select retryCount from (select (payload->'data'->>'retryCount')::int as retryCount from outbox_events where aggregate_id = ? and event_type = 'transaction.completed') x",
                Integer.class, id)).isEqualTo(2);
    }

    @Test
    void exhaustedTransientRetriesParkTheTransactionWithoutCompensating() throws Exception {
        jdbc.update("update retry_policies set max_attempts = 2 where service_code = 'INVENTORY'");
        try {
            UUID id = create("CUS-10006", "STR-CHR-06", 1, "TRANSIENT_INVENTORY_OUTAGE");

            saga.run(id);

            assertThat(statusOf(id)).isEqualTo("PENDING_RECOVERY");
            assertThat(one("select failure_class from transactions where id = ?", id)).isEqualTo("TRANSIENT");
            assertThat(one("select status from payment_authorizations where transaction_id = ?", id))
                    .as("transient failures are not compensated automatically").isEqualTo("AUTHORIZED");
        } finally {
            jdbc.update("update retry_policies set max_attempts = 3 where service_code = 'INVENTORY'");
        }
    }

    @Test
    void digitalOrderSkipsInventory() throws Exception {
        UUID id = createDigital();

        saga.run(id);

        assertThat(statusOf(id)).isEqualTo("COMPLETED");
        assertThat(stepStatuses(id)).containsExactly("SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "SKIPPED", "SUCCEEDED");
        assertThat(events(id)).doesNotContain("inventory.reserved");
    }

    @Test
    void duplicateTriggersExecuteTheSagaOnce() throws Exception {
        UUID id = create("CUS-10009", "STR-AUD-01", 2, null);

        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                runs.add(pool.submit(() -> {
                    start.await();
                    saga.run(id);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : runs) {
                f.get();
            }
        }
        saga.run(id);   // and once more, sequentially, after completion

        assertThat(statusOf(id)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select count(*) from orders where transaction_id = ?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select sum(attempts) from transaction_steps where transaction_id = ?", Integer.class, id)).isEqualTo(5);
        assertThat(events(id)).filteredOn("transaction.completed"::equals).hasSize(1);
    }

    @Test
    void concurrentOrdersNeverOversellScarceStock() throws Exception {
        // STR-LTD-08 starts with 3 units; reset in case another test touched it.
        jdbc.update("update inventory_items set reserved = 0 where product_id = (select id from products where sku = 'STR-LTD-08')");
        jdbc.update("update inventory_reservations set status = 'RELEASED' where product_id = (select id from products where sku = 'STR-LTD-08')");
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ids.add(create("CUS-10010", "STR-LTD-08", 1, null));
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> runs = ids.stream().map(id -> pool.submit(() -> {
                start.await();
                saga.run(id);
                return null;
            })).collect(java.util.stream.Collectors.toList());
            start.countDown();
            for (Future<?> f : runs) {
                f.get();
            }
        }

        Map<String, Long> outcomes = new java.util.TreeMap<>();
        ids.forEach(id -> outcomes.merge(statusOf(id), 1L, Long::sum));
        assertThat(outcomes).containsEntry("COMPLETED", 3L).containsEntry("COMPENSATED", 5L);
        assertThat(jdbc.queryForObject(
                "select reserved from inventory_items where product_id = (select id from products where sku = 'STR-LTD-08')",
                Integer.class)).isEqualTo(3);
    }

    @Test
    void timelineTellsTheStoryInOrder() throws Exception {
        UUID id = create("CUS-10002", "STR-KBD-02", 1, "INVENTORY_FAILURE");
        saga.run(id);

        var body = mvc.perform(get("/api/v1/transactions/" + id + "/timeline").header("Authorization", ops.bearer()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode entries = json.readTree(body);

        List<String> titles = new ArrayList<>();
        entries.forEach(e -> titles.add(e.get("title").asText()));
        assertThat(titles.getFirst()).isEqualTo("Transaction created");
        assertThat(titles).contains("Status → VALIDATING", "Status → COMPENSATING", "Status → COMPENSATED",
                "INVENTORY_RESERVATION failed", "PAYMENT_AUTHORIZATION compensated", "transaction.compensated");
        List<String> times = new ArrayList<>();
        entries.forEach(e -> times.add(e.get("at").asText()));
        assertThat(times).isSorted();
    }

    private UUID create(String customerRef, String sku, int quantity, String scenario) throws Exception {
        String body = """
                {"type":"ORDER_FULFILLMENT","customerRef":"%s","items":[{"sku":"%s","quantity":%d}],
                 "payment":{"tokenRef":"tok_sim_visa"}%s}""".formatted(customerRef, sku, quantity,
                scenario == null ? "" : ",\"scenario\":\"" + scenario + "\"");
        return submit(body);
    }

    private UUID createDigital() throws Exception {
        return submit("""
                {"type":"DIGITAL_ORDER","customerRef":"CUS-10001","items":[{"sku":"STR-SUB-02","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_visa"}}""");
    }

    private UUID submit(String body) throws Exception {
        String response = mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer())
                        .header("Idempotency-Key", "saga-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }

    private String statusOf(UUID id) {
        return one("select status from transactions where id = ?", id);
    }

    private List<String> stepStatuses(UUID id) {
        return jdbc.queryForList("select status from transaction_steps where transaction_id = ? order by sequence", String.class, id);
    }

    private List<String> events(UUID id) {
        return jdbc.queryForList("select event_type from outbox_events where aggregate_id = ? order by created_at, id", String.class, id);
    }

    private String one(String sql, UUID id) {
        return jdbc.queryForObject(sql, String.class, id);
    }
}
