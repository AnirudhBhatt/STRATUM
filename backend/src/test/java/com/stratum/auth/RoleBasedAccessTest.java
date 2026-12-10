package com.stratum.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/** Permissions are enforced by the backend for every role, independent of what the UI shows. */
@IntegrationTest
class RoleBasedAccessTest {

    private static final String ORDER = """
            {"type":"ORDER_FULFILLMENT","customerRef":"CUS-10003","items":[{"sku":"STR-KBD-02","quantity":1}],
             "payment":{"tokenRef":"tok_sim_visa"}%s}""";

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;

    @ParameterizedTest(name = "{0} create → {1}")
    @CsvSource({
            "ADMINISTRATOR, 202",
            "OPERATIONS_ENGINEER, 202",
            "ANALYST, 403",
            "VIEWER, 403"})
    void createTransaction(String role, int expected) throws Exception {
        var user = users.signIn(mvc, role);
        mvc.perform(post("/api/v1/transactions").header("Authorization", user.bearer())
                        .header("Idempotency-Key", "rbac-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER.formatted("")))
                .andExpect(status().is(expected));
    }

    @ParameterizedTest(name = "{0} fault scenario → {1}")
    @CsvSource({
            "ADMINISTRATOR, 202",
            "OPERATIONS_ENGINEER, 202"})
    void faultScenariosNeedSimulationPermission(String role, int expected) throws Exception {
        var user = users.signIn(mvc, role);
        mvc.perform(post("/api/v1/transactions").header("Authorization", user.bearer())
                        .header("Idempotency-Key", "rbac-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ORDER.formatted(",\"scenario\":\"INVENTORY_FAILURE\"")))
                .andExpect(status().is(expected));
    }

    @ParameterizedTest(name = "{0} list → 200")
    @CsvSource({"ADMINISTRATOR", "OPERATIONS_ENGINEER", "ANALYST", "VIEWER"})
    void everyRoleCanReadTransactions(String role) throws Exception {
        var user = users.signIn(mvc, role);
        mvc.perform(get("/api/v1/transactions").header("Authorization", user.bearer()))
                .andExpect(status().isOk());
    }

    @org.junit.jupiter.api.Test
    void forbiddenResponseIsAProblemDocument() throws Exception {
        var viewer = users.signIn(mvc, "VIEWER");
        mvc.perform(post("/api/v1/transactions").header("Authorization", viewer.bearer())
                        .header("Idempotency-Key", "rbac-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER.formatted("")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    @org.junit.jupiter.api.Test
    void anonymousCallsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/transactions")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/transactions").header("Idempotency-Key", "anon-12345678")
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER.formatted("")))
                .andExpect(status().isUnauthorized());
    }
}
