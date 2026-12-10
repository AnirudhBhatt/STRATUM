package com.stratum.reliability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class ServiceHealthStatusTest {

    private static final Duration TIMEOUT = Duration.ofMillis(1000);

    @Test
    void statusFollowsTheDocumentedRules() {
        assertThat(ServiceHealthMonitor.status(window(0, 0, "CLOSED", 0), TIMEOUT)).isEqualTo("UNKNOWN");
        assertThat(ServiceHealthMonitor.status(window(0, 0, "OPEN", 0), TIMEOUT)).isEqualTo("DOWN");
        assertThat(ServiceHealthMonitor.status(window(10, 5, "CLOSED", 10), TIMEOUT)).isEqualTo("DOWN");
        assertThat(ServiceHealthMonitor.status(window(100, 5, "CLOSED", 10), TIMEOUT)).isEqualTo("DEGRADED");
        assertThat(ServiceHealthMonitor.status(window(100, 0, "HALF_OPEN", 10), TIMEOUT)).isEqualTo("DEGRADED");
        assertThat(ServiceHealthMonitor.status(window(100, 0, "CLOSED", 900), TIMEOUT)).as("p95 above 80% of timeout").isEqualTo("DEGRADED");
        assertThat(ServiceHealthMonitor.status(window(100, 4, "CLOSED", 10), TIMEOUT)).isEqualTo("HEALTHY");
    }

    @Test
    void percentilesUseNearestRank() {
        double[] latencies = new double[100];
        for (int i = 0; i < 100; i++) {
            latencies[i] = i + 1;
        }
        var w = new ServiceMetrics.Window(Instant.EPOCH, Instant.EPOCH.plusSeconds(15), 100, 0, latencies, null, "CLOSED");
        assertThat(w.percentile(50)).isEqualTo(50.0);
        assertThat(w.percentile(95)).isEqualTo(95.0);
        assertThat(w.percentile(99)).isEqualTo(99.0);
    }

    private static ServiceMetrics.Window window(int requests, int errors, String circuit, double latency) {
        double[] latencies = new double[requests];
        java.util.Arrays.fill(latencies, latency);
        return new ServiceMetrics.Window(Instant.EPOCH, Instant.EPOCH.plusSeconds(15), requests, errors, latencies, null, circuit);
    }
}
