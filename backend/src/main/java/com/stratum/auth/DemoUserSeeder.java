package com.stratum.auth;

import java.time.Clock;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.auth.domain.RefreshTokenRepository;
import com.stratum.auth.domain.RoleRepository;
import com.stratum.auth.domain.User;
import com.stratum.auth.domain.UserRepository;
import com.stratum.auth.security.TokenDenyList;

/**
 * Creates one demonstration user per role in local development. The password comes from the environment
 * (STRATUM_DEMO_PASSWORD); nothing is created if it is missing, so no default credential ever exists.
 *
 * <p>STRATUM_DEMO_ADMIN_PASSWORD optionally gives the administrator a password of their own, so the shared one can be
 * handed out. It is applied on every start, also to an administrator created earlier, whose sessions then end.
 */
@Component
@ConditionalOnProperty(name = "stratum.demo.seed-users", havingValue = "true")
class DemoUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoUserSeeder.class);

    private record DemoUser(String email, String name, String role) {
    }

    private static final String ADMIN_EMAIL = "admin@stratum.local";

    private static final List<DemoUser> USERS = List.of(
            new DemoUser(ADMIN_EMAIL, "Avery Admin", "ADMINISTRATOR"),
            new DemoUser("ops@stratum.local", "Oren Operations", "OPERATIONS_ENGINEER"),
            new DemoUser("analyst@stratum.local", "Ana Analyst", "ANALYST"),
            new DemoUser("viewer@stratum.local", "Vic Viewer", "VIEWER"));

    private final UserRepository users;
    private final RoleRepository roles;
    private final RefreshTokenRepository refreshTokens;
    private final TokenDenyList denyList;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final String password;
    private final String adminPassword;

    DemoUserSeeder(UserRepository users, RoleRepository roles, RefreshTokenRepository refreshTokens, TokenDenyList denyList,
                   PasswordEncoder passwordEncoder, Clock clock,
                   @Value("${stratum.demo.password:}") String password,
                   @Value("${stratum.demo.admin-password:}") String adminPassword) {
        this.users = users;
        this.roles = roles;
        this.refreshTokens = refreshTokens;
        this.denyList = denyList;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.password = password;
        this.adminPassword = adminPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (password == null || password.length() < 12) {
            log.warn("Demo users not created: set STRATUM_DEMO_PASSWORD (12+ characters) to enable them");
            return;
        }
        boolean ownAdminPassword = !adminPassword.isBlank();
        if (ownAdminPassword && adminPassword.length() < 12) {
            // Falling back to the shared password here would quietly leave the administrator open.
            throw new IllegalStateException("STRATUM_DEMO_ADMIN_PASSWORD must have at least 12 characters");
        }
        for (DemoUser demo : USERS) {
            boolean separate = ownAdminPassword && ADMIN_EMAIL.equals(demo.email());
            String initial = separate ? adminPassword : password;
            var existing = users.findByEmailIgnoreCase(demo.email());
            if (existing.isPresent()) {
                if (separate) {
                    applyPassword(existing.get(), initial);
                }
                continue;
            }
            var role = roles.findByCode(demo.role()).orElseThrow();
            users.save(new User(demo.email(), demo.name(), passwordEncoder.encode(initial), Set.of(role), clock.instant()));
            log.info("Created demo user {} ({})", demo.email(), demo.role());
        }
    }

    private void applyPassword(User user, String wanted) {
        if (passwordEncoder.matches(wanted, user.getPasswordHash())) {
            return;
        }
        var now = clock.instant();
        user.changePassword(passwordEncoder.encode(wanted), now);
        refreshTokens.revokeAllForUser(user.getId(), now);
        denyList.revokeUser(user.getId());
        log.info("Set a separate password for demo user {} and ended their sessions", user.getEmail());
    }
}
