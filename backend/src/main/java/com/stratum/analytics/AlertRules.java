package com.stratum.analytics;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.stratum.reliability.ServiceHealthQueries;
import com.stratum.reliability.ServiceMetrics;
import com.stratum.reliability.ServiceRegistry;

/**
 * The alert rules. Each rule reads recorded state and returns what it detected right now; the engine turns
 * detections into alerts and resolves alerts whose condition is no longer detected. Every description quotes the
 * observed values, and every alert says how to investigate.
 */
@Component
class AlertRules {

    enum Severity { CRITICAL, HIGH, MEDIUM, LOW }

    enum Category { TRANSACTIONS, LATENCY, RETRIES, EVENTS, SERVICE_HEALTH, RECOVERY }

    record Detection(String ruleCode, String subject, Severity severity, Category category, String title,
                     String description, String investigation, String serviceCode, UUID transactionId,
                     Map<String, Object> evidence) {

        String fingerprint() {
            return subject == null ? ruleCode : ruleCode + ":" + subject;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final AlertProperties props;
    private final ServiceRegistry registry;
    private final ServiceMetrics metrics;
    private final ServiceHealthQueries health;

    AlertRules(JdbcTemplate jdbc, Clock clock, AlertProperties props, ServiceRegistry registry, ServiceMetrics metrics,
               ServiceHealthQueries health) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
        this.registry = registry;
        this.metrics = metrics;
        this.health = health;
    }

    List<Detection> evaluate() {
        List<Detection> out = new ArrayList<>();
        Instant since = clock.instant().minus(props.lookBack());
        compensationFailed(out);
        transactionsParked(out);
        failureRate(out, since);
        latency(out, since);
        retries(out, since);
        circuits(out);
        degradedServices(out);
        deadLetters(out);
        outbox(out);
        return out;
    }

    private void compensationFailed(List<Detection> out) {
        jdbc.query("""
                select t.id, t.reference, s.step_type, s.service_code, s.failure_code, s.compensation_attempts
                from transactions t join transaction_steps s on s.transaction_id = t.id
                where t.status = 'PENDING_RECOVERY' and s.status = 'COMPENSATION_FAILED'""", rs -> {
            String ref = rs.getString(2);
            String step = rs.getString(3);
            out.add(new Detection("COMPENSATION_FAILED", rs.getString(1), Severity.CRITICAL, Category.RECOVERY,
                    "Compensation failed for " + ref,
                    "Undoing " + step + " of " + ref + " failed after " + rs.getInt(6) + " attempts (" + rs.getString(5)
                            + "). The undo chain stopped there, so earlier steps are still in effect.",
                    """
                            1. Open the transaction and read the failed step's error.
                            2. Check the health and circuit of the %s service.
                            3. When the service answers again, retry the transaction: compensation continues where it stopped.
                            4. Do not resume forward: a transaction whose undo has begun can only be completed as compensated."""
                            .formatted(rs.getString(4)),
                    rs.getString(4), UUID.fromString(rs.getString(1)),
                    map("reference", ref, "step", step, "failureCode", rs.getString(5), "compensationAttempts", rs.getInt(6))));
        });
    }

    private void transactionsParked(List<Detection> out) {
        List<String> refs = new ArrayList<>();
        Instant[] oldest = {null};
        jdbc.query("""
                select t.reference, t.updated_at from transactions t
                where t.status = 'PENDING_RECOVERY'
                  and not exists (select 1 from transaction_steps s where s.transaction_id = t.id and s.status = 'COMPENSATION_FAILED')
                order by t.updated_at""", rs -> {
            refs.add(rs.getString(1));
            if (oldest[0] == null) {
                oldest[0] = rs.getTimestamp(2).toInstant();
            }
        });
        if (refs.isEmpty()) {
            return;
        }
        out.add(new Detection("TRANSACTIONS_PARKED", null, Severity.HIGH, Category.RECOVERY,
                refs.size() + (refs.size() == 1 ? " transaction is" : " transactions are") + " waiting for recovery",
                refs.size() + " transaction(s) stopped on a transient failure and are parked in PENDING_RECOVERY. "
                        + "The oldest has waited since " + oldest[0] + ".",
                """
                        1. Filter the transaction explorer by status Pending recovery.
                        2. Check the services they stopped on: an open circuit or a DOWN fault profile usually explains a group.
                        3. Automatic recovery retries them with backoff; once the service is healthy you can also retry them by hand.""",
                null, null, map("count", refs.size(), "references", refs.subList(0, Math.min(20, refs.size())),
                "oldestSince", oldest[0].toString())));
    }

    private void failureRate(List<Detection> out, Instant since) {
        jdbc.query("""
                select count(*), count(*) filter (where status in ('FAILED', 'COMPENSATED'))
                from transactions where completed_at >= ? and status in ('COMPLETED', 'FAILED', 'COMPENSATED')""", rs -> {
            long finished = rs.getLong(1);
            long bad = rs.getLong(2);
            if (finished < props.minimumSample() || (double) bad / finished < props.failureRateThreshold()) {
                return;
            }
            double rate = (double) bad / finished;
            out.add(new Detection("FAILURE_RATE_SPIKE", null, Severity.HIGH, Category.TRANSACTIONS,
                    "Failure rate " + percent(rate) + " over the last " + minutes() + " minutes",
                    bad + " of " + finished + " transactions finished in the last " + minutes() + " minutes ended FAILED or COMPENSATED ("
                            + percent(rate) + ", threshold " + percent(props.failureRateThreshold()) + ").",
                    """
                            1. Open Analytics, failure breakdown, to see which step and failure code dominate.
                            2. Permanent failures (declines, stock, credit) point at the requests; transient ones point at a service.
                            3. Check the Services page for degraded services and fault profiles left on.""",
                    null, null, map("finished", finished, "failedOrCompensated", bad, "rate", rate,
                    "threshold", props.failureRateThreshold())));
        }, ts(since));
    }

    private void latency(List<Detection> out, Instant since) {
        jdbc.query("""
                select count(*), percentile_cont(0.95) within group (order by extract(epoch from completed_at - started_at) * 1000)
                from transactions where status = 'COMPLETED' and started_at is not null and completed_at >= ?""", rs -> {
            long n = rs.getLong(1);
            double p95 = rs.getDouble(2);
            if (rs.wasNull() || n < props.minimumSample() || p95 < props.latencyP95ThresholdMs()) {
                return;
            }
            out.add(new Detection("LATENCY_P95_HIGH", null, Severity.MEDIUM, Category.LATENCY,
                    "Transaction p95 " + Math.round(p95) + " ms",
                    "The 95th percentile duration of the " + n + " transactions completed in the last " + minutes()
                            + " minutes is " + Math.round(p95) + " ms (threshold " + props.latencyP95ThresholdMs() + " ms).",
                    """
                            1. Open Analytics, latency by step, to find the slow step.
                            2. Check that service's p95 on the Services page and any latency in its fault profile.
                            3. Retries add latency: compare with the retry breakdown.""",
                    null, null, map("p95Ms", Math.round(p95), "sampleSize", n, "thresholdMs", props.latencyP95ThresholdMs())));
        }, ts(since));
    }

    private void retries(List<Detection> out, Instant since) {
        jdbc.query("""
                select s.service_code, coalesce(sum(s.attempts - 1), 0), count(*)
                from transaction_steps s join transactions t on t.id = s.transaction_id
                where t.created_at >= ? and s.attempts > 1
                group by s.service_code""", rs -> {
            long extra = rs.getLong(2);
            if (extra < props.retryThreshold()) {
                return;
            }
            String service = rs.getString(1);
            out.add(new Detection("RETRY_STORM", service, Severity.MEDIUM, Category.RETRIES,
                    service + " needed " + extra + " retries",
                    "Calls to " + service + " were retried " + extra + " times across " + rs.getLong(3)
                            + " steps in the last " + minutes() + " minutes (threshold " + props.retryThreshold() + ").",
                    """
                            1. Retries mean transient failures: check the service's error rate and fault profile.
                            2. If the service is struggling, its circuit breaker will open and fail fast instead.
                            3. Review its retry policy under Administration if retries are too aggressive.""",
                    service, null, map("retries", extra, "steps", rs.getLong(3))));
        }, ts(since));
    }

    private void circuits(List<Detection> out) {
        for (var s : registry.list()) {
            if ("OPEN".equals(metrics.circuitState(s.code()))) {
                out.add(new Detection("CIRCUIT_OPEN", s.code(), Severity.HIGH, Category.SERVICE_HEALTH,
                        s.name() + " circuit is open",
                        "The circuit breaker for " + s.name() + " opened after repeated failures. Calls fail fast with "
                                + "CIRCUIT_OPEN until a trial call succeeds.",
                        """
                                1. Check the service's recent error rate and its fault profile.
                                2. Transactions that hit the open circuit are parked, not failed: they recover once it closes.
                                3. The breaker tries again by itself after its wait time; nothing needs resetting by hand.""",
                        s.code(), null, map("circuitState", "OPEN")));
            }
        }
    }

    private void degradedServices(List<Detection> out) {
        var latest = health.latest();
        for (var s : registry.list()) {
            var point = latest.get(s.code());
            if (point == null || "OPEN".equals(metrics.circuitState(s.code()))
                    || !("DEGRADED".equals(point.status()) || "DOWN".equals(point.status()))
                    || point.windowEnd().isBefore(clock.instant().minus(props.lookBack()))) {
                continue;
            }
            boolean down = "DOWN".equals(point.status());
            out.add(new Detection("SERVICE_" + point.status(), s.code(), down ? Severity.HIGH : Severity.MEDIUM,
                    Category.SERVICE_HEALTH, s.name() + " is " + point.status().toLowerCase(),
                    "In its latest window " + s.name() + " handled " + point.requests() + " calls with " + point.errors()
                            + " errors" + (point.p95Ms() != null ? " and a p95 of " + Math.round(point.p95Ms()) + " ms" : "") + ".",
                    """
                            1. Open the service on the Services page and look at its error rate and latency over time.
                            2. A fault profile set by an operator is the usual cause in this environment.
                            3. Transient errors are retried by the Saga; watch for parked transactions.""",
                    s.code(), null, map("status", point.status(), "requests", point.requests(), "errors", point.errors(),
                    "p95Ms", point.p95Ms(), "windowEnd", point.windowEnd().toString())));
        }
    }

    private void deadLetters(List<Detection> out) {
        jdbc.query("""
                select consumer_name, count(*), min(dead_lettered_at) from dead_letter_events where status = 'OPEN'
                group by consumer_name""", rs -> {
            String consumer = rs.getString(1);
            long n = rs.getLong(2);
            out.add(new Detection("DEAD_LETTERS_OPEN", consumer, Severity.HIGH, Category.EVENTS,
                    n + " dead-lettered event" + (n == 1 ? "" : "s") + " for " + consumer,
                    "Consumer " + consumer + " gave up on " + n + " event(s); the oldest has waited since "
                            + rs.getTimestamp(3).toInstant() + ".",
                    """
                            1. Open Events, dead letters, and read the recorded error of each entry.
                            2. Fix the cause, then replay: replays keep the event id, so the consumer will not apply it twice.
                            3. Discard, with a reason, only events that must never be applied.""",
                    null, null, map("consumer", consumer, "open", n)));
        });
    }

    private void outbox(List<Detection> out) {
        jdbc.query("""
                select count(*), min(created_at), count(*) filter (where status = 'FAILED')
                from outbox_events where status in ('PENDING', 'FAILED')""", rs -> {
            long n = rs.getLong(1);
            Timestamp oldest = rs.getTimestamp(2);
            if (n == 0 || oldest.toInstant().isAfter(clock.instant().minus(props.outboxStuckAfter()))) {
                return;
            }
            out.add(new Detection("OUTBOX_BACKLOG", null, Severity.HIGH, Category.EVENTS,
                    n + " event(s) waiting to be published",
                    n + " outbox rows are not published (" + rs.getLong(3) + " failed); the oldest was written at "
                            + oldest.toInstant() + ".",
                    """
                            1. Check that Kafka is reachable from the application.
                            2. Look at the outbox summary on the Events page for the last publish error.
                            3. Rows publish in order per transaction, so one stuck row holds back that transaction's later events.""",
                    null, null, map("unpublished", n, "failed", rs.getLong(3), "oldest", oldest.toInstant().toString())));
        });
    }

    private long minutes() {
        return props.lookBack().toMinutes();
    }

    private static String percent(double rate) {
        return Math.round(rate * 1000) / 10.0 + "%";
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
