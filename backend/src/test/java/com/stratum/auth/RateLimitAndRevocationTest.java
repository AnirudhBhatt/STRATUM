package com.stratum.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.GenericContainer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

/** Redis-backed limits and token revocation, with the documented limits scaled down so they are reachable. */
@IntegrationTest
@TestPropertySource(properties = {
        "stratum.rate-limit.login-per-minute=3",
        "stratum.rate-limit.writes-per-minute=4",
        "stratum.rate-limit.reads-per-minute=6"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RateLimitAndRevocationTest {

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired ObjectMapper json;
    @Autowired GenericContainer<?> redis;

    record Session(String bearer, String refreshCookie) {
    }

    @Test
    @Order(1)
    void loginIsLimitedPerClientAddress() throws Exception {
        String email = users.create("VIEWER");
        for (int i = 0; i < 3; i++) {
            login(email, "198.51.100.10").andExpect(status().isOk())
                    .andExpect(header().string("RateLimit-Limit", "3"))
                    .andExpect(header().string("RateLimit-Remaining", String.valueOf(2 - i)));
        }
        login(email, "198.51.100.10")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("RateLimit-Remaining", "0"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        login(email, "198.51.100.11").andExpect(status().isOk());   // another client is unaffected
    }

    @Test
    @Order(2)
    void readsAndWritesAreLimitedPerUser() throws Exception {
        Session alice = signIn("VIEWER", "198.51.100.20");
        Session bob = signIn("VIEWER", "198.51.100.21");
        for (int i = 0; i < 6; i++) {
            mvc.perform(get("/api/v1/transactions").header("Authorization", alice.bearer())).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/transactions").header("Authorization", alice.bearer()))
                .andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/v1/transactions").header("Authorization", bob.bearer())).andExpect(status().isOk());

        Session ops = signIn("OPERATIONS_ENGINEER", "198.51.100.22");
        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer()).header("Idempotency-Key", "rl-" + i)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());   // counted even when the request itself is invalid
        }
        mvc.perform(post("/api/v1/transactions").header("Authorization", ops.bearer()).header("Idempotency-Key", "rl-x")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isTooManyRequests());
        // Writes and reads have separate budgets.
        mvc.perform(get("/api/v1/transactions").header("Authorization", ops.bearer())).andExpect(status().isOk());
    }

    @Test
    @Order(3)
    void logoutRevokesTheAccessTokenImmediately() throws Exception {
        Session first = signIn("ANALYST", "198.51.100.30");
        Session second = signIn("ANALYST", "198.51.100.31");
        mvc.perform(get("/api/v1/auth/me").header("Authorization", first.bearer())).andExpect(status().isOk());

        mvc.perform(post("/api/v1/auth/logout").header("Authorization", first.bearer())
                        .cookie(new Cookie("stratum_refresh", first.refreshCookie()))
                        .with(from("198.51.100.30")))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/me").header("Authorization", first.bearer())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", second.bearer()))
                .andExpect(status().isOk());   // other sessions are unaffected
    }

    @Test
    @Order(3)
    void demotingOrDisablingAUserRevokesTheAccessTokensTheyHold() throws Exception {
        Session admin = signIn("ADMINISTRATOR", "198.51.100.50");
        Session ops = signIn("OPERATIONS_ENGINEER", "198.51.100.51");
        Session analyst = signIn("ANALYST", "198.51.100.52");
        String opsId = idOf(ops);
        String analystId = idOf(analyst);

        mvc.perform(patch("/api/v1/admin/users/{id}", opsId).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isOk());
        // The old token still says OPERATIONS_ENGINEER; it must stop working now, not when it expires.
        mvc.perform(get("/api/v1/auth/me").header("Authorization", ops.bearer())).andExpect(status().isUnauthorized());

        mvc.perform(patch("/api/v1/admin/users/{id}", analystId).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", analyst.bearer())).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/auth/me").header("Authorization", admin.bearer())).andExpect(status().isOk());   // others unaffected
    }

    private String idOf(Session session) throws Exception {
        var me = mvc.perform(get("/api/v1/auth/me").header("Authorization", session.bearer())).andExpect(status().isOk()).andReturn();
        return json.readTree(me.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @Order(4)
    void withRedisDownRequestsAreServedAndTheLimiterFailsOpen() throws Exception {
        Session s = signIn("VIEWER", "198.51.100.40");
        redis.stop();
        for (int i = 0; i < 8; i++) {   // above the read limit, but nothing can be counted
            mvc.perform(get("/api/v1/transactions").header("Authorization", s.bearer())).andExpect(status().isOk());
        }
        long start = System.nanoTime();
        mvc.perform(get("/api/v1/auth/me").header("Authorization", s.bearer())).andExpect(status().isOk());
        // After the first failure Redis is paused for a few seconds, so requests do not wait for its timeout.
        assertThat((System.nanoTime() - start) / 1_000_000).as("ms per request with Redis down").isLessThan(150);
    }

    private org.springframework.test.web.servlet.ResultActions login(String email, String ip) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").with(from(ip)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new TestUsers.Credentials(email, TestUsers.PASSWORD))));
    }

    private Session signIn(String role, String ip) throws Exception {
        var result = login(users.create(role), ip).andExpect(status().isOk()).andReturn();
        String token = json.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
        return new Session("Bearer " + token, result.getResponse().getCookie("stratum_refresh").getValue());
    }

    private static RequestPostProcessor from(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }
}
