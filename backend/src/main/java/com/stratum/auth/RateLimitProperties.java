package com.stratum.auth;

import jakarta.validation.constraints.Min;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Per-minute request limits (see docs/05-api.md, "Rate limits"). */
@Validated
@ConfigurationProperties(prefix = "stratum.rate-limit")
public record RateLimitProperties(boolean enabled, @Min(1) int loginPerMinute, @Min(1) int writesPerMinute,
                                  @Min(1) int readsPerMinute) {
}
