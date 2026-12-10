package com.stratum.auth;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.stratum.support.IntegrationTest;
import com.stratum.support.TestUsers;

@IntegrationTest
class AuthApiTest {

    @Autowired MockMvc mvc;
    @Autowired TestUsers users;
    @Autowired JdbcTemplate jdbc;

    @Test
    void loginIssuesAccessTokenAndHttpOnlyRefreshCookie() throws Exception {
        String email = users.create("ANALYST");

        mvc.perform(login(email, TestUsers.PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.roles", hasItem("ANALYST")))
                .andExpect(jsonPath("$.user.permissions", hasItem("AUDIT_READ")))
                .andExpect(jsonPath("$.user.permissions", not(hasItem("TRANSACTION_CREATE"))))
                .andExpect(cookie().httpOnly("stratum_refresh", true))
                .andExpect(cookie().path("stratum_refresh", "/api/v1/auth"))
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Strict")));
    }

    @Test
    void wrongPasswordAndUnknownUserAreIndistinguishable() throws Exception {
        String email = users.create("VIEWER");

        mvc.perform(login(email, "wrong password!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Email or password is incorrect"));
        mvc.perform(login("nobody@test.local", "wrong password!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Email or password is incorrect"));
    }

    @Test
    void accountLocksAfterFiveFailuresEvenForTheCorrectPassword() throws Exception {
        String email = users.create("VIEWER");
        for (int i = 0; i < 5; i++) {
            mvc.perform(login(email, "wrong password!")).andExpect(status().isUnauthorized());
        }

        mvc.perform(login(email, TestUsers.PASSWORD)).andExpect(status().isUnauthorized());

        Integer lockedAudits = jdbc.queryForObject(
                "select count(*) from audit_logs a join users u on a.actor_id = u.id where u.email = ? and a.action = 'ACCOUNT_LOCKED'",
                Integer.class, email);
        org.assertj.core.api.Assertions.assertThat(lockedAudits).isEqualTo(1);
    }

    @Test
    void refreshRotatesTokenAndReuseOfTheOldTokenRevokesTheSession() throws Exception {
        var session = users.signIn(mvc, "VIEWER");

        var rotated = mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("stratum_refresh", session.refreshCookie())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn().getResponse().getCookie("stratum_refresh").getValue();
        org.assertj.core.api.Assertions.assertThat(rotated).isNotEqualTo(session.refreshCookie());

        // A stolen, already-rotated token is presented: reject it and kill the whole family.
        mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("stratum_refresh", session.refreshCookie())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        // The legitimate newest token is now revoked too.
        mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("stratum_refresh", rotated)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesRefreshTokenAndClearsCookie() throws Exception {
        var session = users.signIn(mvc, "VIEWER");

        mvc.perform(post("/api/v1/auth/logout").cookie(new Cookie("stratum_refresh", session.refreshCookie())))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("stratum_refresh", 0));
        mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("stratum_refresh", session.refreshCookie())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void meReturnsCallerAndRequiresToken() throws Exception {
        var session = users.signIn(mvc, "OPERATIONS_ENGINEER");

        mvc.perform(get("/api/v1/auth/me").header("Authorization", session.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(session.email()));
        mvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    @Test
    void tamperedTokenIsRejected() throws Exception {
        var session = users.signIn(mvc, "ADMINISTRATOR");
        String token = session.accessToken();
        String tampered = token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA");

        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized());
    }

    private static org.springframework.test.web.servlet.RequestBuilder login(String email, String password) {
        return post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
    }
}
