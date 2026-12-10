package com.stratum;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// No in-memory user store: users live in PostgreSQL and authenticate through AuthService.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class StratumApplication {

    public static void main(String[] args) {
        SpringApplication.run(StratumApplication.class, args);
    }
}
