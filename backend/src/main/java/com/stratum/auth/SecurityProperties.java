package com.stratum.auth;

import java.time.Duration;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Security settings. The JWT secret has no default and must be at least 256 bits; startup fails otherwise. */
@Validated
@ConfigurationProperties(prefix = "stratum.security")
public record SecurityProperties(Jwt jwt, RefreshToken refreshToken, Login login, Cors cors) {

    public record Jwt(@NotBlank @Size(min = 32, message = "must be at least 32 characters (256 bits)") String secret,
                      @NotBlank String issuer,
                      @NotNull Duration accessTokenTtl) {
    }

    public record RefreshToken(@NotNull Duration ttl, boolean cookieSecure) {
    }

    public record Login(int maxFailedAttempts, @NotNull Duration lockoutDuration) {
    }

    public record Cors(List<String> allowedOrigins) {
    }
}
