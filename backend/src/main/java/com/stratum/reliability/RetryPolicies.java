package com.stratum.reliability;

import java.time.Duration;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.common.error.StratumException;

/**
 * Reads retry policies from the database on each Saga step, so an operator's change applies to the next call
 * without a restart. The lookup is a primary-key read and is negligible next to the step itself.
 */
@Service
public class RetryPolicies {

    private final JdbcTemplate jdbc;
    private final AuditRecorder audit;
    private final Clock clock;

    RetryPolicies(JdbcTemplate jdbc, AuditRecorder audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    public List<RetryPolicy> list() {
        return jdbc.query("select service_code, max_attempts, initial_backoff_ms, backoff_multiplier, max_backoff_ms, timeout_ms "
                + "from retry_policies order by service_code", (rs, i) -> new RetryPolicy(rs.getString(1), rs.getInt(2),
                Duration.ofMillis(rs.getInt(3)), rs.getDouble(4), Duration.ofMillis(rs.getInt(5)), Duration.ofMillis(rs.getInt(6))));
    }

    /** Replaces a service's policy; applies from the next call. Range checks are also enforced by the table. */
    @Transactional
    public RetryPolicy update(RetryPolicy policy, UUID actorId) {
        if (policy.maxBackoff().compareTo(policy.initialBackoff()) < 0) {
            throw new StratumException(ErrorCode.VALIDATION_FAILED, "maxBackoffMs must be at least initialBackoffMs");
        }
        RetryPolicy before = list().stream().filter(p -> p.serviceCode().equals(policy.serviceCode())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Retry policy", policy.serviceCode()));
        jdbc.update("""
                        update retry_policies set max_attempts = ?, initial_backoff_ms = ?, backoff_multiplier = ?,
                               max_backoff_ms = ?, timeout_ms = ?, updated_at = ?, updated_by = ?, version = version + 1
                        where service_code = ?""",
                policy.maxAttempts(), policy.initialBackoff().toMillis(), policy.multiplier(), policy.maxBackoff().toMillis(),
                policy.timeout().toMillis(), Timestamp.from(clock.instant()), actorId, policy.serviceCode());
        audit.record(actorId, "RETRY_POLICY_UPDATED", "RETRY_POLICY", policy.serviceCode(),
                Map.of("from", describe(before), "to", describe(policy)));
        return policy;
    }

    private static Map<String, Object> describe(RetryPolicy p) {
        return Map.of("maxAttempts", p.maxAttempts(), "initialBackoffMs", p.initialBackoff().toMillis(),
                "backoffMultiplier", p.multiplier(), "maxBackoffMs", p.maxBackoff().toMillis(), "timeoutMs", p.timeout().toMillis());
    }

    public RetryPolicy forService(String serviceCode) {
        return jdbc.query("""
                        select max_attempts, initial_backoff_ms, backoff_multiplier, max_backoff_ms, timeout_ms
                        from retry_policies where service_code = ?""",
                rs -> rs.next()
                        ? new RetryPolicy(serviceCode, rs.getInt(1), Duration.ofMillis(rs.getInt(2)), rs.getDouble(3),
                                Duration.ofMillis(rs.getInt(4)), Duration.ofMillis(rs.getInt(5)))
                        : RetryPolicy.defaults(serviceCode),
                serviceCode);
    }
}
