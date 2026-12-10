package com.stratum.orchestration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.stratum.common.error.StratumException;
import com.stratum.reliability.RecoveryAttempts;
import com.stratum.transaction.TransactionExecutionService;

/**
 * Background reliability work, every {@code stratum.recovery.scan-interval} on each instance:
 * <ol>
 *   <li><b>Stall detection</b>: in-flight transactions whose heartbeat is older than the stall threshold are moved
 *       to PENDING_RECOVERY (a worker crashed, or the instance died mid-Saga).</li>
 *   <li><b>Automatic recovery</b>: PENDING_RECOVERY transactions whose next attempt is due are recovered.</li>
 * </ol>
 * Several instances can run this safely: parking is version-checked and at most one recovery per transaction can
 * be in flight (unique index).
 */
@Component
public class RecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RecoveryScheduler.class);

    private final JdbcTemplate jdbc;
    private final TransactionExecutionService execution;
    private final RecoveryAttempts attempts;
    private final RecoveryService recovery;
    private final SagaExecutor saga;
    private final Clock clock;
    private final boolean enabled;
    private final Duration stallThreshold;
    private final int maxAutomatic;
    private final Duration baseDelay;

    RecoveryScheduler(JdbcTemplate jdbc, TransactionExecutionService execution, RecoveryAttempts attempts,
                      RecoveryService recovery, SagaExecutor saga, Clock clock,
                      @Value("${stratum.recovery.scheduler-enabled}") boolean enabled,
                      @Value("${stratum.recovery.stall-threshold}") Duration stallThreshold,
                      @Value("${stratum.recovery.auto.max-attempts}") int maxAutomatic,
                      @Value("${stratum.recovery.auto.base-delay}") Duration baseDelay) {
        this.jdbc = jdbc;
        this.execution = execution;
        this.attempts = attempts;
        this.recovery = recovery;
        this.saga = saga;
        this.clock = clock;
        this.enabled = enabled;
        this.stallThreshold = stallThreshold;
        this.maxAutomatic = maxAutomatic;
        this.baseDelay = baseDelay;
    }

    @Scheduled(fixedDelayString = "${stratum.recovery.scan-interval}", initialDelayString = "${stratum.recovery.scan-interval}")
    void scan() {
        if (!enabled) {
            return;
        }
        try {
            detectStalls();
            recoverDue();
        } catch (RuntimeException e) {
            log.warn("Recovery scan failed: {}", e.getMessage());
        }
    }

    /** Parks stalled transactions; returns how many were parked. */
    public int detectStalls() {
        Instant cutoff = clock.instant().minus(stallThreshold);
        List<UUID> candidates = jdbc.queryForList("""
                        select id from transactions
                        where status in ('VALIDATING', 'PROCESSING', 'COMPENSATING') and heartbeat_at < ?
                        order by heartbeat_at limit 100""", UUID.class, Timestamp.from(cutoff));
        int parked = 0;
        for (UUID id : candidates) {
            if (saga.isRunningHere(id)) {
                continue;   // alive on this instance, just slow
            }
            try {
                if (execution.markStalled(id, cutoff)) {
                    int closed = attempts.failInFlight(id);
                    parked++;
                    log.warn("Transaction {} stalled (no heartbeat since before {}); parked for recovery{}", id, cutoff,
                            closed > 0 ? ", lost recovery attempt closed" : "");
                }
            } catch (ObjectOptimisticLockingFailureException raced) {
                log.debug("Transaction {} changed while being parked; it is alive", id);
            }
        }
        return parked;
    }

    /** Starts every automatic recovery that is due; returns how many were started. */
    public int recoverDue() {
        int started = 0;
        for (UUID id : attempts.dueForAutomaticRecovery(maxAutomatic, baseDelay, 50)) {
            try {
                if (recovery.automatic(id).isPresent()) {
                    started++;
                }
            } catch (StratumException | ObjectOptimisticLockingFailureException e) {
                log.debug("Automatic recovery of {} skipped: {}", id, e.getMessage());
            }
        }
        return started;
    }
}
