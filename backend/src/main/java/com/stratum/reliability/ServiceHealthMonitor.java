package com.stratum.reliability;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Writes one {@code service_health_records} row per service per window from the gateway's measurements.
 *
 * <p>Status rules, evaluated in order:
 * <ol>
 *   <li>circuit OPEN → DOWN;</li>
 *   <li>no calls in the window → UNKNOWN (no evidence either way; the UI keeps showing the last known status);</li>
 *   <li>≥ 50 % of calls failed → DOWN;</li>
 *   <li>≥ 5 % failed, circuit HALF_OPEN, or p95 above 80 % of the service's call timeout → DEGRADED;</li>
 *   <li>otherwise HEALTHY.</li>
 * </ol>
 */
@Component
public class ServiceHealthMonitor {

    private static final Logger log = LoggerFactory.getLogger(ServiceHealthMonitor.class);

    private final ServiceRegistry registry;
    private final ServiceMetrics metrics;
    private final RetryPolicies policies;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Duration retention;

    ServiceHealthMonitor(ServiceRegistry registry, ServiceMetrics metrics, RetryPolicies policies, JdbcTemplate jdbc,
                         Clock clock, @Value("${stratum.health.retention}") Duration retention) {
        this.registry = registry;
        this.metrics = metrics;
        this.policies = policies;
        this.jdbc = jdbc;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(fixedDelayString = "${stratum.health.snapshot-interval}", initialDelayString = "${stratum.health.snapshot-interval}")
    void scheduledSnapshot() {
        try {
            snapshot();
        } catch (RuntimeException e) {
            log.warn("Health snapshot failed: {}", e.getMessage());
        }
    }

    /** Closes the current window for every service and stores it. */
    public void snapshot() {
        for (var service : registry.list()) {
            if (service.code().equals("ORCHESTRATOR") || service.code().equals("ANALYTICS")) {
                continue;   // not called through the gateway; their health is the application's own health
            }
            ServiceMetrics.Window w = metrics.drain(service.code());
            String status = status(w, policies.forService(service.code()).timeout());
            jdbc.update("""
                            insert into service_health_records (service_id, status, circuit_state, request_count, error_count,
                                latency_p50_ms, latency_p95_ms, latency_p99_ms, window_start, window_end, last_success_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    service.id(), status, w.circuitState(), w.requests(), w.errors(), w.percentile(50), w.percentile(95),
                    w.percentile(99), Timestamp.from(w.start()), Timestamp.from(w.end()),
                    w.lastSuccessAt() == null ? null : Timestamp.from(w.lastSuccessAt()));
        }
        Instant cutoff = clock.instant().minus(retention);
        jdbc.update("delete from service_health_records where window_end < ?", Timestamp.from(cutoff));
    }

    static String status(ServiceMetrics.Window w, Duration timeout) {
        if ("OPEN".equals(w.circuitState()) || "FORCED_OPEN".equals(w.circuitState())) {
            return "DOWN";
        }
        if (w.requests() == 0) {
            return "UNKNOWN";
        }
        double errorRate = (double) w.errors() / w.requests();
        if (errorRate >= 0.5) {
            return "DOWN";
        }
        Double p95 = w.percentile(95);
        if (errorRate >= 0.05 || "HALF_OPEN".equals(w.circuitState())
                || (p95 != null && p95 > timeout.toMillis() * 0.8)) {
            return "DEGRADED";
        }
        return "HEALTHY";
    }
}
