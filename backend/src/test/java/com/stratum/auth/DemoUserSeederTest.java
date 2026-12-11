package com.stratum.auth;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import com.stratum.auth.domain.RefreshTokenRepository;
import com.stratum.auth.domain.RoleRepository;
import com.stratum.auth.domain.UserRepository;
import com.stratum.auth.security.TokenDenyList;
import com.stratum.support.IntegrationTest;

import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class DemoUserSeederTest {

    private static final String SHARED = "shared demo password";
    private static final String ADMIN_ONLY = "administrator password";

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired RefreshTokenRepository refreshTokens;
    @Autowired TokenDenyList denyList;
    @Autowired PasswordEncoder encoder;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    @AfterEach
    void retireDemoUsers() {
        // Renamed, not deleted: the append-only audit log refers to them.
        jdbc.update("update users set email = id || '@retired.local' where email like '%@stratum.local'");
    }

    @Test
    void administratorCanHaveAPasswordOfTheirOwn() throws Exception {
        seed(ADMIN_ONLY);

        login("admin@stratum.local", ADMIN_ONLY).andExpect(status().isOk());
        login("admin@stratum.local", SHARED).andExpect(status().isUnauthorized());
        for (String user : new String[] {"ops", "analyst", "viewer"}) {
            login(user + "@stratum.local", SHARED).andExpect(status().isOk());
            login(user + "@stratum.local", ADMIN_ONLY).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void settingItLaterReplacesTheSharedPasswordAndEndsTheOldSessions() throws Exception {
        seed("");
        var response = login("admin@stratum.local", SHARED).andExpect(status().isOk()).andReturn().getResponse();
        Cookie refresh = response.getCookie("stratum_refresh");
        String accessToken = json.readTree(response.getContentAsString()).get("accessToken").asText();

        seed(ADMIN_ONLY);

        login("admin@stratum.local", SHARED).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(refresh)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + accessToken)).andExpect(status().isUnauthorized());
        var current = login("admin@stratum.local", ADMIN_ONLY).andExpect(status().isOk()).andReturn().getResponse();

        seed(ADMIN_ONLY);   // a restart with the same value leaves sessions alone
        mvc.perform(post("/api/v1/auth/refresh").cookie(current.getCookie("stratum_refresh"))).andExpect(status().isOk());
    }

    @Test
    void refusesAShortAdministratorPassword() {
        assertThatThrownBy(() -> seed("short")).hasMessageContaining("STRATUM_DEMO_ADMIN_PASSWORD");
    }

    private void seed(String adminPassword) {
        var seeder = new DemoUserSeeder(users, roles, refreshTokens, denyList, encoder, Clock.systemUTC(), SHARED, adminPassword);
        tx.executeWithoutResult(s -> seeder.run(null));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new com.stratum.support.TestUsers.Credentials(email, password))));
    }
}
