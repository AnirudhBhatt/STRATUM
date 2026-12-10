package com.stratum.reliability;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Operator-controlled behaviour of a simulated service (column {@code service_registry.fault_profile}).
 * <ul>
 *   <li>NORMAL: calls behave as implemented;</li>
 *   <li>DEGRADED: each call is delayed by {@code latencyMs ± latencyJitterMs} and fails with probability
 *       {@code errorRate} as if the service had answered 503;</li>
 *   <li>DOWN: every call fails as unavailable.</li>
 * </ul>
 * Injected failures are transient by definition: they model an unhealthy service, not a business rejection.
 */
public record FaultProfile(
        @NotNull Mode mode,
        @DecimalMin("0.0") @DecimalMax("1.0") Double errorRate,
        @Min(0) @Max(30_000) Integer latencyMs,
        @Min(0) @Max(10_000) Integer latencyJitterMs) {

    public enum Mode { NORMAL, DEGRADED, DOWN }

    public static final FaultProfile NORMAL = new FaultProfile(Mode.NORMAL, null, null, null);

    /** Drops fields that have no effect in the chosen mode, so stored profiles stay unambiguous. */
    public FaultProfile normalized() {
        return switch (mode) {
            case NORMAL, DOWN -> new FaultProfile(mode, null, null, null);
            case DEGRADED -> new FaultProfile(mode, errorRate == null ? 0.0 : errorRate,
                    latencyMs == null ? 0 : latencyMs, latencyJitterMs == null ? 0 : latencyJitterMs);
        };
    }

    public double effectiveErrorRate() {
        return mode == Mode.DEGRADED && errorRate != null ? errorRate : 0.0;
    }

    public int effectiveLatencyMs() {
        return mode == Mode.DEGRADED && latencyMs != null ? latencyMs : 0;
    }

    public int effectiveJitterMs() {
        return mode == Mode.DEGRADED && latencyJitterMs != null ? latencyJitterMs : 0;
    }
}
