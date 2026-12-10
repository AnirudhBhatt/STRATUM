package com.stratum.reliability;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Reads the stored health snapshots. Every number comes from measured calls; windows without calls say so. */
@Service
public class ServiceHealthQueries {

    public record HealthPoint(String serviceCode, String status, String circuitState, int requests, int errors,
                              Double p50Ms, Double p95Ms, Double p99Ms, Instant windowStart, Instant windowEnd,
                              Instant lastSuccessAt) {

        public Double errorRate() {
            return requests == 0 ? null : (double) errors / requests;
        }

        public double throughputPerSecond() {
            double seconds = Math.max(0.001, Duration.between(windowStart, windowEnd).toMillis() / 1000.0);
            return requests / seconds;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    ServiceHealthQueries(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public List<HealthPoint> history(String serviceCode, Duration window) {
        return jdbc.query(SELECT + " where s.code = ? and h.window_end >= ? order by h.window_end",
                (rs, i) -> map(rs), serviceCode, Timestamp.from(clock.instant().minus(window)));
    }

    /** Latest snapshot per service. */
    public Map<String, HealthPoint> latest() {
        return jdbc.query("""
                        select distinct on (h.service_id) s.code, h.status, h.circuit_state, h.request_count, h.error_count,
                               h.latency_p50_ms, h.latency_p95_ms, h.latency_p99_ms, h.window_start, h.window_end, h.last_success_at
                        from service_health_records h join service_registry s on s.id = h.service_id
                        order by h.service_id, h.window_end desc""", (rs, i) -> map(rs))
                .stream().collect(Collectors.toMap(HealthPoint::serviceCode, Function.identity()));
    }

    /** Latest status that was based on evidence (not UNKNOWN), within {@code within}. */
    public Map<String, String> lastKnownStatus(Duration within) {
        return jdbc.query("""
                        select distinct on (h.service_id) s.code, h.status
                        from service_health_records h join service_registry s on s.id = h.service_id
                        where h.status <> 'UNKNOWN' and h.window_end >= ?
                        order by h.service_id, h.window_end desc""",
                (rs, i) -> Map.entry(rs.getString(1), rs.getString(2)), Timestamp.from(clock.instant().minus(within)))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static final String SELECT = """
            select s.code, h.status, h.circuit_state, h.request_count, h.error_count, h.latency_p50_ms, h.latency_p95_ms,
                   h.latency_p99_ms, h.window_start, h.window_end, h.last_success_at
            from service_health_records h join service_registry s on s.id = h.service_id""";

    private static HealthPoint map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new HealthPoint(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                number(rs, 6), number(rs, 7), number(rs, 8), rs.getTimestamp(9).toInstant(), rs.getTimestamp(10).toInstant(),
                Optional.ofNullable(rs.getTimestamp(11)).map(Timestamp::toInstant).orElse(null));
    }

    private static Double number(java.sql.ResultSet rs, int column) throws java.sql.SQLException {
        var value = rs.getBigDecimal(column);
        return value == null ? null : value.doubleValue();
    }
}
