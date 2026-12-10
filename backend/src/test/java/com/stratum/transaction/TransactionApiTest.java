package com.stratum.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

@IntegrationTest
class TransactionApiTest {

    static final String VALID_ORDER = """
            {"type":"ORDER_FULFILLMENT","customerRef":"CUS-10001",
             "items":[{"sku":"STR-AUD-01","quantity":2},{"sku":"STR-LMP-07","quantity":1}],
             "payment":{"tokenRef":"tok_sim_visa"}}""";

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
    void createsTransactionWithServerComputedAmountPlannedStepsOutboxEventAndAudit() throws Exception {
        var response = mvc.perform(create(VALID_ORDER, newKey()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", startsWith("/api/v1/transactions/")))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.reference").value(org.hamcrest.Matchers.matchesPattern("STR-[0-9A-Z]{8}")))
                .andExpect(jsonPath("$.amount").value(587.00))   // 2 × 249 + 89
                .andExpect(jsonPath("$.customerRef").value("CUS-10001"))
                .andExpect(jsonPath("$.steps", hasSize(5)))
                .andExpect(jsonPath("$.steps[0].stepType").value("CUSTOMER_VALIDATION"))
                .andExpect(jsonPath("$.steps[3].compensable").value(true))
                .andExpect(jsonPath("$.allowedTransitions[0]").value("VALIDATING"))
                .andReturn().getResponse();
        UUID id = UUID.fromString(json.readTree(response.getContentAsString()).get("id").asText());
        String correlationId = response.getHeader("X-Correlation-Id");

        assertThat(jdbc.queryForObject(
                "select count(*) from outbox_events where aggregate_id = ? and event_type = 'transaction.created' and status = 'PENDING'",
                Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select payload->>'correlationId' from outbox_events where aggregate_id = ?", String.class, id))
                .isEqualTo(correlationId);
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_logs where resource_id = ? and action = 'TRANSACTION_CREATED'",
                Integer.class, id.toString())).isEqualTo(1);
    }

    @Test
    void oversizedBodyIsRefusedBeforeParsing() throws Exception {
        String huge = "{\"type\":\"ORDER_FULFILLMENT\",\"customerRef\":\"" + "x".repeat(70 * 1024) + "\"}";
        mvc.perform(create(huge, newKey()))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void sameKeyAndBodyReplaysTheOriginalTransaction() throws Exception {
        String key = newKey();
        String firstId = idOf(mvc.perform(create(VALID_ORDER, key)).andExpect(status().isAccepted()).andReturn()
                .getResponse().getContentAsString());

        mvc.perform(create(VALID_ORDER, key))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(firstId));

        assertThat(jdbc.queryForObject("select count(*) from idempotency_records where idempotency_key = ?",
                Integer.class, key)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() throws Exception {
        String key = newKey();
        mvc.perform(create(VALID_ORDER, key)).andExpect(status().isAccepted());

        mvc.perform(create(VALID_ORDER.replace("\"quantity\":2", "\"quantity\":3"), key))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void idempotencyKeysAreScopedPerUser() throws Exception {
        String key = newKey();
        var other = users.signIn(mvc, "OPERATIONS_ENGINEER");

        String a = idOf(mvc.perform(create(VALID_ORDER, key)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        String b = idOf(mvc.perform(create(VALID_ORDER, key, other.bearer()))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void invalidRequestReturnsFieldErrorsAndWritesNothing() throws Exception {
        long before = count("transactions");
        String invalid = """
                {"type":"ORDER_FULFILLMENT","customerRef":"bob","items":[{"sku":"STR-AUD-01","quantity":0}],
                 "payment":{"tokenRef":"4111111111111111"}}""";

        mvc.perform(create(invalid, newKey()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[*].field").value(org.hamcrest.Matchers.containsInAnyOrder(
                        "customerRef", "items[0].quantity", "payment.tokenRef")));

        assertThat(count("transactions")).isEqualTo(before);
    }

    @Test
    void businessRuleViolationsRollBackEverything() throws Exception {
        long transactions = count("transactions");
        long outbox = count("outbox_events");
        long idempotency = count("idempotency_records");

        mvc.perform(create(VALID_ORDER.replace("STR-LMP-07", "STR-NOPE-99"), newKey()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNKNOWN_PRODUCT"));
        mvc.perform(create(VALID_ORDER.replace("CUS-10001", "CUS-99999"), newKey()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNKNOWN_CUSTOMER"));
        mvc.perform(create(VALID_ORDER.replace("ORDER_FULFILLMENT", "DIGITAL_ORDER"), newKey()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_ITEMS"));

        assertThat(count("transactions")).isEqualTo(transactions);
        assertThat(count("outbox_events")).isEqualTo(outbox);
        assertThat(count("idempotency_records")).isEqualTo(idempotency);
    }

    @Test
    void missingIdempotencyKeyAndUnknownFieldsAreRejected() throws Exception {
        mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_ORDER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Required header 'Idempotency-Key' is missing"));
        mvc.perform(create(VALID_ORDER.replace("\"type\"", "\"amount\":1,\"type\""), newKey()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void listFiltersSortsAndPaginates() throws Exception {
        String digital = """
                {"type":"DIGITAL_ORDER","customerRef":"CUS-10002","items":[{"sku":"STR-SUB-01","quantity":1}],
                 "payment":{"tokenRef":"tok_sim_mastercard"}}""";
        String reference = json.readTree(mvc.perform(create(digital, newKey())).andReturn().getResponse()
                .getContentAsString()).get("reference").asText();

        mvc.perform(get("/api/v1/transactions").param("q", reference).header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].type").value("DIGITAL_ORDER"))
                .andExpect(jsonPath("$.items[0].stepCount").value(5))
                .andExpect(jsonPath("$.page.totalItems").value(1));

        mvc.perform(get("/api/v1/transactions").param("type", "DIGITAL_ORDER").param("status", "CREATED")
                        .param("size", "1").param("sort", "amount,asc").header("Authorization", ops.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.page.size").value(1));

        mvc.perform(get("/api/v1/transactions").param("sort", "passwordHash,asc").header("Authorization", ops.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/transactions").param("size", "1000").header("Authorization", ops.bearer()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownTransactionIs404WithProblemBody() throws Exception {
        mvc.perform(get("/api/v1/transactions/" + UUID.randomUUID()).header("Authorization", ops.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/transactions/not-a-uuid").header("Authorization", ops.bearer()))
                .andExpect(status().isBadRequest());
    }

    private MockHttpServletRequestBuilder create(String body, String key) {
        return create(body, key, ops.bearer());
    }

    private MockHttpServletRequestBuilder create(String body, String key, String bearer) {
        return post("/api/v1/transactions")
                .header("Authorization", bearer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private String idOf(String body) throws Exception {
        return json.readTree(body).get("id").asText();
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    static String newKey() {
        return "test-" + UUID.randomUUID();
    }
}
