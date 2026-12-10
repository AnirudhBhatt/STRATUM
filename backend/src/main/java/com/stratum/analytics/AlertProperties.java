package com.stratum.analytics;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Thresholds of the alert rules ({@code stratum.alerts.*}). */
@Validated
@ConfigurationProperties("stratum.alerts")
public record AlertProperties(
        boolean enabled,
        @NotNull Duration evaluationInterval,
        /** Look-back window for the rate rules (failure rate, retries, latency). */
        @NotNull Duration lookBack,
        /** A rate rule needs at least this many finished transactions before it may fire. */
        @Min(1) int minimumSample,
        @DecimalMin("0.0") @DecimalMax("1.0") double failureRateThreshold,
        @Min(1) long latencyP95ThresholdMs,
        @Min(1) int retryThreshold,
        @NotNull Duration outboxStuckAfter) {
}
