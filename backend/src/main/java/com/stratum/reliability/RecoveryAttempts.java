package com.stratum.reliability;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;
import com.stratum.common.id.Ids;

/**
 * History of recovery actions per transaction (table {@code recovery_attempts}). A partial unique index allows
 * only one STARTED attempt per transaction, so two operators (or an operator and the automatic recovery)
 * cannot recover the same transaction at the same time.
 */
@Service
public class RecoveryAttempts {

    public enum Trigger { AUTOMATIC, MANUAL }

    public enum Action { RESUME, RETRY_STEP, COMPENSATE }

    public enum Outcome { STARTED, SUCCEEDED, FAILED, REJECTED }

    public record Attempt(UUID id, UUID transactionId, Trigger trigger, Action action, String fromStatus, Outcome outcome,
                          String reason, UUID requestedBy, Instant startedAt, Instant finishedAt) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    RecoveryAttempts(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Registers a recovery as in flight. Joins the caller's transaction, which also changes the transaction state. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID start(UUID transactionId, Trigger trigger, Action action, String fromStatus, String reason, UUID requestedBy) {
        UUID id = Ids.uuidV7();
        try {
            jdbc.update("""
                            insert into recovery_attempts (id, transaction_id, trigger, action, from_status, outcome, reason,
                                                           requested_by, started_at)
                            values (?, ?, ?, ?, ?, 'STARTED', ?, ?, ?)""",
                    id, transactionId, trigger.name(), action.name(), fromStatus, reason, requestedBy, Timestamp.from(clock.instant()));
        } catch (DuplicateKeyException e) {
            throw new StratumException(ErrorCode.RECOVERY_IN_PROGRESS, "A recovery of this transaction is already running");
        }
        return id;
    }

    @Transactional
    public void finish(UUID attemptId, Outcome outcome) {
        jdbc.update("update recovery_attempts set outcome = ?, finished_at = ? where id = ? and outcome = 'STARTED'",
                outcome.name(), Timestamp.from(clock.instant()), attemptId);
    }

    /**
     * Records a decision not to act (for example, the automatic budget is spent and only an operator may decide).
     * It counts as an automatic attempt, so the transaction is not picked up again.
     */
    @Transactional
    public void reject(UUID transactionId, Trigger trigger, Action action, String fromStatus, String reason) {
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("""
                        insert into recovery_attempts (id, transaction_id, trigger, action, from_status, outcome, reason,
                                                       started_at, finished_at)
                        values (?, ?, ?, ?, ?, 'REJECTED', ?, ?, ?)""",
                Ids.uuidV7(), transactionId, trigger.name(), action.name(), fromStatus, reason, now, now);
    }

    /** Closes an attempt whose worker was lost (the transaction stalled again), so a new recovery can start. */
    @Transactional
    public int failInFlight(UUID transactionId) {
        return jdbc.update("update recovery_attempts set outcome = 'FAILED', finished_at = ? where transaction_id = ? and outcome = 'STARTED'",
                Timestamp.from(clock.instant()), transactionId);
    }

    @Transactional(readOnly = true)
    public List<Attempt> history(UUID transactionId) {
        return jdbc.query("""
                        select id, transaction_id, trigger, action, from_status, outcome, reason, requested_by, started_at, finished_at
                        from recovery_attempts where transaction_id = ? order by started_at, id""",
                (rs, i) -> new Attempt(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), Trigger.valueOf(rs.getString(3)),
                        Action.valueOf(rs.getString(4)), rs.getString(5), Outcome.valueOf(rs.getString(6)), rs.getString(7),
                        rs.getObject(8, UUID.class), rs.getTimestamp(9).toInstant(),
                        Optional.ofNullable(rs.getTimestamp(10)).map(Timestamp::toInstant).orElse(null)),
                transactionId);
    }

    @Transactional(readOnly = true)
    public int automaticCount(UUID transactionId) {
        return jdbc.queryForObject("select count(*) from recovery_attempts where transaction_id = ? and trigger = 'AUTOMATIC'",
                Integer.class, transactionId);
    }

    /**
     * PENDING_RECOVERY transactions whose next automatic attempt is due: no attempt in flight, and the last
     * attempt (or the parking itself) lies at least {@code baseDelay × 2^automaticAttemptsSoFar} in the past.
     * Up to {@code maxAutomatic} resumes plus one final attempt are allowed.
     */
    @Transactional(readOnly = true)
    public List<UUID> dueForAutomaticRecovery(int maxAutomatic, java.time.Duration baseDelay, int limit) {
        return jdbc.queryForList("""
                        select t.id from transactions t
                        left join lateral (
                            select count(*) filter (where r.trigger = 'AUTOMATIC') as auto_count,
                                   count(*) filter (where r.outcome = 'STARTED') as in_flight,
                                   max(coalesce(r.finished_at, r.started_at)) as last_at
                            from recovery_attempts r where r.transaction_id = t.id) r on true
                        where t.status = 'PENDING_RECOVERY'
                          and r.in_flight = 0
                          and r.auto_count <= ?
                          and coalesce(r.last_at, t.updated_at)
                              + (? * power(2, r.auto_count)) * interval '1 millisecond' <= ?
                        order by t.updated_at
                        limit ?""",
                UUID.class, maxAutomatic, baseDelay.toMillis(), Timestamp.from(clock.instant()), limit);
    }
}
