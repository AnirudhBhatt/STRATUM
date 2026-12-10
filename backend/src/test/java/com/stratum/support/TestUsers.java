package com.stratum.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.auth.domain.RoleRepository;
import com.stratum.auth.domain.User;
import com.stratum.auth.domain.UserRepository;

/** Creates users with a given role and signs them in through the real login endpoint. */
@TestComponent
public class TestUsers {

    public static final String PASSWORD = "correct horse battery staple";

    public record SignedIn(UUID id, String email, String accessToken, String refreshCookie) {
        public String bearer() {
            return "Bearer " + accessToken;
        }
    }

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    TestUsers(UserRepository users, RoleRepository roles, PasswordEncoder encoder, TransactionTemplate tx, ObjectMapper json) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.tx = tx;
        this.json = json;
    }

    public String create(String roleCode) {
        String email = roleCode.toLowerCase() + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        tx.executeWithoutResult(s -> users.save(new User(email, "Test " + roleCode, encoder.encode(PASSWORD),
                Set.of(roles.findByCode(roleCode).orElseThrow()), Clock.systemUTC().instant())));
        return email;
    }

    public SignedIn signIn(MockMvc mvc, String roleCode) throws Exception {
        String email = create(roleCode);
        var result = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Credentials(email, PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        var body = json.readTree(result.getResponse().getContentAsString());
        String cookie = result.getResponse().getCookie("stratum_refresh").getValue();
        return new SignedIn(UUID.fromString(body.at("/user/id").asText()), email, body.get("accessToken").asText(), cookie);
    }

    public record Credentials(String email, String password) {
    }
}
