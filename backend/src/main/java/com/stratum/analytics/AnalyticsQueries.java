package com.stratum.analytics;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only analytics over the recorded rows (transactions, steps, recovery attempts, events). Nothing here is
 * estimated or sampled: every figure is a SQL aggregate, and {@code sampleSize} says how many rows it rests on.
 * Percentiles are null when there is nothing to measure, never zero.
 */
@Service
@Transactional(readOnly = true)
public class AnalyticsQueries {

    public record Percentiles(Double p50Ms, Double p95Ms, Double p99Ms, long sampleSize) {
    }

    public record Overview(Instant from, Instant to, long accepted, Map<String, Long> byStatus, long finished,
                           Double successRate, double throughputPerMinute, Percentiles duration,
                           long pendingRecoveryNow, long inFlightNow, long openDeadLetters, long outboxPending,
                           long openAlerts, Map<String, Long> alertsBySeverity) {
    }

    public record ThroughputPoint(Instant bucketStart, long accepted, long completed, long failed, long compensated) {
    }

    public record LatencyPoint(Instant bucketStart, Double p50Ms, Double p95Ms, Double p99Ms, long sampleSize) {
    }

    public record StepLatency(String stepType, String serviceCode, Double p50Ms, Double p95Ms, Double p99Ms, long sampleSize) {
    }

    public record Latency(Percentiles overall, List<LatencyPoint> series, List<StepLatency> bySteps) {
    }

    public record FailureCount(String stepType, String serviceCode, String failureCode, String failureClass, long count) {
    }

    public record StepRetries(String stepType, long executions, long retriedExecutions, long extraAttempts) {
    }

    public record FailureRates(long finished, long failedOrCompensated, Double failureRate,
                               List<FailureCount> byFailure, List<StepRetries> retries) {
    }

    public record RecoveryOutcome(String trigger, String action, String outcome, long count) {
    }

    public record Recovery(long attempts, long succeeded, long failed, long rejected, long inFlight, Double successRate,
                           Percentiles timeToRecover, List<RecoveryOutcome> breakdown) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    AnalyticsQueries(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Overview overview(Duration window) {
        Instant to = clock.instant();
        Instant from = to.minus(window);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        jdbc.query("select status, count(*) from transactions where created_at >= ? group by status order by status",
                rs -> {
                    byStatus.put(rs.getString(1), rs.getLong(2));
                }, ts(from));
        long accepted = byStatus.values().stream().mapToLong(Long::longValue).sum();
        long finished = count("select count(*) from transactions where completed_at >= ? and status in ('COMPLETED','FAILED','COMPENSATED')", from);
        long completed = count("select count(*) from transactions where completed_at >= ? and status = 'COMPLETED'", from);
        Map<String, Long> alerts = new LinkedHashMap<>();
        jdbc.query("select severity, count(*) from alerts where status <> 'RESOLVED' group by severity", rs -> {
            alerts.put(rs.getString(1), rs.getLong(2));
        });
        return new Overview(from, to, accepted, byStatus, finished,
                finished == 0 ? null : (double) completed / finished,
                accepted / Math.max(1.0, window.toSeconds() / 60.0),
                durationPercentiles(from, to),
                count("select count(*) from transactions where status = 'PENDING_RECOVERY'"),
                count("select count(*) from transactions where status in ('CREATED','VALIDATING','PROCESSING','COMPENSATING')"),
                count("select count(*) from dead_letter_events where status = 'OPEN'"),
                count("select count(*) from outbox_events where status = 'PENDING'"),
                alerts.values().stream().mapToLong(Long::longValue).sum(), alerts);
    }

    public List<ThroughputPoint> throughput(Duration window, Duration bucket) {
        Instant to = clock.instant();
        Instant from = to.minus(window);
        // Buckets are aligned to the epoch so the same bucket always has the same start, whatever "now" is.
        return jdbc.query("""
                        with buckets as (
                            select generate_series(to_timestamp(floor(extract(epoch from ?::timestamptz) / ?) * ?),
                                                   ?::timestamptz, make_interval(secs => ?)) as bucket_start)
                        select b.bucket_start,
                               (select count(*) from transactions t where t.created_at >= b.bucket_start
                                    and t.created_at < b.bucket_start + make_interval(secs => ?)),
                               (select count(*) from transactions t where t.status = 'COMPLETED' and t.completed_at >= b.bucket_start
                                    and t.completed_at < b.bucket_start + make_interval(secs => ?)),
                               (select count(*) from transactions t where t.status = 'FAILED' and t.completed_at >= b.bucket_start
                                    and t.completed_at < b.bucket_start + make_interval(secs => ?)),
                               (select count(*) from transactions t where t.status = 'COMPENSATED' and t.completed_at >= b.bucket_start
                                    and t.completed_at < b.bucket_start + make_interval(secs => ?))
                        from buckets b order by b.bucket_start""",
                (rs, i) -> new ThroughputPoint(rs.getTimestamp(1).toInstant(), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)),
                ts(from), bucket.toSeconds(), bucket.toSeconds(), ts(to), bucket.toSeconds(),
                bucket.toSeconds(), bucket.toSeconds(), bucket.toSeconds(), bucket.toSeconds());
    }

    public Latency latency(Duration window, Duration bucket) {
        Instant to = clock.instant();
        Instant from = to.minus(window);
        List<LatencyPoint> series = jdbc.query("""
                        select to_timestamp(floor(extract(epoch from completed_at) / ?) * ?) as bucket_start,
                               percentile_cont(0.50) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.95) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.99) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               count(*)
                        from transactions
                        where status = 'COMPLETED' and completed_at >= ? and started_at is not null
                        group by 1 order by 1""",
                (rs, i) -> new LatencyPoint(rs.getTimestamp(1).toInstant(), number(rs, 2), number(rs, 3), number(rs, 4), rs.getLong(5)),
                bucket.toSeconds(), bucket.toSeconds(), ts(from));
        List<StepLatency> steps = jdbc.query("""
                        select step_type, service_code,
                               percentile_cont(0.50) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.95) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.99) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               count(*)
                        from transaction_steps
                        where status in ('SUCCEEDED', 'COMPENSATED') and started_at is not null and completed_at >= ?
                        group by step_type, service_code order by min(sequence)""",
                (rs, i) -> new StepLatency(rs.getString(1), rs.getString(2), number(rs, 3), number(rs, 4), number(rs, 5), rs.getLong(6)),
                ts(from));
        return new Latency(durationPercentiles(from, to), series, steps);
    }

    public FailureRates failureRates(Duration window) {
        Instant from = clock.instant().minus(window);
        long finished = count("select count(*) from transactions where completed_at >= ? and status in ('COMPLETED','FAILED','COMPENSATED')", from);
        long bad = count("select count(*) from transactions where completed_at >= ? and status in ('FAILED','COMPENSATED')", from);
        List<FailureCount> failures = jdbc.query("""
                        select s.step_type, s.service_code, s.failure_code, s.failure_class, count(*)
                        from transaction_steps s join transactions t on t.id = s.transaction_id
                        where t.created_at >= ? and s.failure_code is not null
                        group by 1, 2, 3, 4 order by 5 desc, 1""",
                (rs, i) -> new FailureCount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)),
                ts(from));
        List<StepRetries> retries = jdbc.query("""
                        select s.step_type, count(*) filter (where s.attempts > 0),
                               count(*) filter (where s.attempts > 1), coalesce(sum(greatest(s.attempts - 1, 0)), 0)
                        from transaction_steps s join transactions t on t.id = s.transaction_id
                        where t.created_at >= ?
                        group by s.step_type order by min(s.sequence)""",
                (rs, i) -> new StepRetries(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)), ts(from));
        return new FailureRates(finished, bad, finished == 0 ? null : (double) bad / finished, failures, retries);
    }

    public Recovery recovery(Duration window) {
        Instant from = clock.instant().minus(window);
        List<RecoveryOutcome> breakdown = jdbc.query("""
                        select trigger, action, outcome, count(*) from recovery_attempts where started_at >= ?
                        group by 1, 2, 3 order by 1, 2, 3""",
                (rs, i) -> new RecoveryOutcome(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)), ts(from));
        long attempts = breakdown.stream().mapToLong(RecoveryOutcome::count).sum();
        long succeeded = sum(breakdown, "SUCCEEDED");
        long failed = sum(breakdown, "FAILED");
        Percentiles ttr = jdbc.queryForObject("""
                        select percentile_cont(0.50) within group (order by extract(epoch from finished_at - started_at) * 1000),
                               percentile_cont(0.95) within group (order by extract(epoch from finished_at - started_at) * 1000),
                               percentile_cont(0.99) within group (order by extract(epoch from finished_at - started_at) * 1000),
                               count(*)
                        from recovery_attempts where started_at >= ? and outcome = 'SUCCEEDED' and finished_at is not null""",
                (rs, i) -> new Percentiles(number(rs, 1), number(rs, 2), number(rs, 3), rs.getLong(4)), ts(from));
        return new Recovery(attempts, succeeded, failed, sum(breakdown, "REJECTED"), sum(breakdown, "STARTED"),
                succeeded + failed == 0 ? null : (double) succeeded / (succeeded + failed), ttr, breakdown);
    }

    private Percentiles durationPercentiles(Instant from, Instant to) {
        return jdbc.queryForObject("""
                        select percentile_cont(0.50) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.95) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               percentile_cont(0.99) within group (order by extract(epoch from completed_at - started_at) * 1000),
                               count(*)
                        from transactions
                        where status = 'COMPLETED' and started_at is not null and completed_at >= ? and completed_at <= ?""",
                (rs, i) -> new Percentiles(number(rs, 1), number(rs, 2), number(rs, 3), rs.getLong(4)), ts(from), ts(to));
    }

    private static long sum(List<RecoveryOutcome> rows, String outcome) {
        return rows.stream().filter(r -> r.outcome().equals(outcome)).mapToLong(RecoveryOutcome::count).sum();
    }

    private long count(String sql, Object... args) {
        Object[] converted = java.util.Arrays.stream(args).map(a -> a instanceof Instant i ? ts(i) : a).toArray();
        Long n = jdbc.queryForObject(sql, Long.class, converted);
        return n == null ? 0 : n;
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Double number(ResultSet rs, int column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : Math.round(value * 10.0) / 10.0;
    }
}
