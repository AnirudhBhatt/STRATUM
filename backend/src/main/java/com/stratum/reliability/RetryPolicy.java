package com.stratum.reliability;

import java.time.Duration;

/** Retry settings for calls to one logical service (table retry_policies, editable by operators). */
public record RetryPolicy(String serviceCode, int maxAttempts, Duration initialBackoff, double multiplier,
                          Duration maxBackoff, Duration timeout) {

    /** Exponential backoff before retry number {@code retry} (1-based), capped at {@link #maxBackoff}. */
    public Duration backoffBeforeRetry(int retry) {
        double millis = initialBackoff.toMillis() * Math.pow(multiplier, Math.max(0, retry - 1));
        return Duration.ofMillis((long) Math.min(millis, maxBackoff.toMillis()));
    }

    public static RetryPolicy defaults(String serviceCode) {
        return new RetryPolicy(serviceCode, 3, Duration.ofMillis(200), 2.0, Duration.ofSeconds(2), Duration.ofMillis(1500));
    }
}
