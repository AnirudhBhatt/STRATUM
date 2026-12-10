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

import com.stratum.auth.domain.RoleRepository;
import com.stratum.auth.domain.User;
import com.stratum.auth.domain.UserRepository;

/**
 * Creates one demonstration user per role in local development. The password comes from the environment
 * (STRATUM_DEMO_PASSWORD); nothing is created if it is missing, so no default credential ever exists.
 */
@Component
@ConditionalOnProperty(name = "stratum.demo.seed-users", havingValue = "true")
class DemoUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoUserSeeder.class);

    private record DemoUser(String email, String name, String role) {
    }

    private static final List<DemoUser> USERS = List.of(
            new DemoUser("admin@stratum.local", "Avery Admin", "ADMINISTRATOR"),
            new DemoUser("ops@stratum.local", "Oren Operations", "OPERATIONS_ENGINEER"),
            new DemoUser("analyst@stratum.local", "Ana Analyst", "ANALYST"),
            new DemoUser("viewer@stratum.local", "Vic Viewer", "VIEWER"));

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final String password;

    DemoUserSeeder(UserRepository users, RoleRepository roles, PasswordEncoder passwordEncoder, Clock clock,
                   @Value("${stratum.demo.password:}") String password) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (password == null || password.length() < 12) {
            log.warn("Demo users not created: set STRATUM_DEMO_PASSWORD (12+ characters) to enable them");
            return;
        }
        for (DemoUser demo : USERS) {
            if (users.findByEmailIgnoreCase(demo.email()).isPresent()) {
                continue;
            }
            var role = roles.findByCode(demo.role()).orElseThrow();
            users.save(new User(demo.email(), demo.name(), passwordEncoder.encode(password), Set.of(role), clock.instant()));
            log.info("Created demo user {} ({})", demo.email(), demo.role());
        }
    }
}
