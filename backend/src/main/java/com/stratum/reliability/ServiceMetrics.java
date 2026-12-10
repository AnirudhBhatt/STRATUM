package com.stratum.reliability;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * Measurements of real calls to each logical service, collected in memory between health snapshots.
 * Nothing here is estimated: every sample is one call that the gateway actually timed.
 */
@Component
public class ServiceMetrics {

    /** What one call amounted to, from the caller's point of view. */
    public enum Outcome {
        /** The service answered (including a business rejection such as a declined payment). */
        ANSWERED,
        /** Timeout, outage, injected fault or open circuit: the service did not give an answer. */
        FAILED
    }

    /** Calls measured in one window. Latencies are in milliseconds, sorted. */
    public record Window(Instant start, Instant end, int requests, int errors, double[] latenciesMs,
                         Instant lastSuccessAt, String circuitState) {

        public Double percentile(double p) {
            if (latenciesMs.length == 0) {
                return null;
            }
            int index = (int) Math.ceil(p / 100.0 * latenciesMs.length) - 1;
            return latenciesMs[Math.max(0, Math.min(index, latenciesMs.length - 1))];
        }
    }

    private static final class Accumulator {
        private final List<Double> latencies = new ArrayList<>();
        private int errors;
        private Instant start;
        private Instant lastSuccessAt;
        private String circuitState = "CLOSED";
    }

    private final Map<String, Accumulator> services = new ConcurrentHashMap<>();
    private final Clock clock;

    ServiceMetrics(Clock clock) {
        this.clock = clock;
    }

    public void record(String serviceCode, long elapsedNanos, Outcome outcome) {
        Accumulator acc = accumulator(serviceCode);
        synchronized (acc) {
            acc.latencies.add(elapsedNanos / 1_000_000.0);
            if (outcome == Outcome.FAILED) {
                acc.errors++;
            } else {
                acc.lastSuccessAt = clock.instant();
            }
        }
    }

    public void circuitState(String serviceCode, String state) {
        Accumulator acc = accumulator(serviceCode);
        synchronized (acc) {
            acc.circuitState = state;
        }
    }

    public String circuitState(String serviceCode) {
        Accumulator acc = accumulator(serviceCode);
        synchronized (acc) {
            return acc.circuitState;
        }
    }

    /** Returns the measurements since the previous drain and starts a new window. */
    public Window drain(String serviceCode) {
        Accumulator acc = accumulator(serviceCode);
        Instant now = clock.instant();
        synchronized (acc) {
            double[] latencies = acc.latencies.stream().mapToDouble(Double::doubleValue).toArray();
            Arrays.sort(latencies);
            Window window = new Window(acc.start, now, latencies.length, acc.errors, latencies, acc.lastSuccessAt, acc.circuitState);
            acc.latencies.clear();
            acc.errors = 0;
            acc.start = now;
            return window;
        }
    }

    private Accumulator accumulator(String serviceCode) {
        return services.computeIfAbsent(serviceCode, code -> {
            Accumulator acc = new Accumulator();
            acc.start = clock.instant();
            return acc;
        });
    }
}
