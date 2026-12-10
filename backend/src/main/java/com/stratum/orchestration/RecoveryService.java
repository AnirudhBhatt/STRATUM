package com.stratum.orchestration;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;
import com.stratum.reliability.RecoveryAttempts;
import com.stratum.reliability.RecoveryAttempts.Action;
import com.stratum.reliability.RecoveryAttempts.Outcome;
import com.stratum.reliability.RecoveryAttempts.Trigger;
import com.stratum.transaction.TransactionExecutionService;
import com.stratum.transaction.TransactionExecutionService.RecoveryView;
import com.stratum.transaction.domain.TransactionStatus;

/**
 * Takes transactions out of PENDING_RECOVERY, on an operator's request or automatically.
 *
 * <p>Starting a recovery is one database transaction: the {@code recovery_attempts} row (unique while in flight),
 * the state change and the audit entry. The Saga then continues on the recovery executor and the attempt is
 * closed with the outcome. If that worker dies, the transaction stalls again and the stall detector closes the
 * attempt as FAILED, so the transaction never gets stuck behind a dead attempt.
 *
 * <p>Rules:
 * <ul>
 *   <li>Only PENDING_RECOVERY can be recovered. FAILED is reached only by permanent validation failures, which
 *       are never retried.</li>
 *   <li>Once compensation has begun, it can only be finished: RESUME is refused.</li>
 *   <li>Once every step up to the pivot has succeeded, the order is paid and reserved: COMPENSATE is refused and
 *       the Saga can only go forward.</li>
 * </ul>
 */
@Service
public class RecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryService.class);

    public record Accepted(UUID transactionId, UUID attemptId, Action action, TransactionStatus from) {
    }

    private final TransactionExecutionService execution;
    private final RecoveryAttempts attempts;
    private final SagaExecutor saga;
    private final AuditRecorder audit;
    private final TaskExecutor executor;
    private final TransactionTemplate tx;
    private final int maxAutomatic;

    RecoveryService(TransactionExecutionService execution, RecoveryAttempts attempts, SagaExecutor saga, AuditRecorder audit,
                    @Qualifier("recoveryExecutor") TaskExecutor executor, PlatformTransactionManager txManager,
                    @Value("${stratum.recovery.auto.max-attempts}") int maxAutomatic) {
        this.execution = execution;
        this.attempts = attempts;
        this.saga = saga;
        this.audit = audit;
        this.executor = executor;
        this.tx = new TransactionTemplate(txManager);
        this.maxAutomatic = maxAutomatic;
    }

    /** POST /transactions/{id}/retry: try the failed step again (forward, or the failed compensation). */
    public Accepted retry(UUID transactionId, UUID actorId) {
        RecoveryView view = execution.recoveryView(transactionId);
        if (view.status() == TransactionStatus.FAILED) {
            throw new StratumException(ErrorCode.PERMANENT_FAILURE, "Transaction " + view.reference()
                    + " was rejected permanently (" + view.failureClass() + "); retrying cannot succeed");
        }
        requireParked(view);
        return begin(view, Trigger.MANUAL, Action.RETRY_STEP, view.compensationStarted(), null, actorId);
    }

    /** POST /transactions/{id}/recover with an explicit action and reason. */
    public Accepted recover(UUID transactionId, Action action, String reason, UUID actorId) {
        RecoveryView view = execution.recoveryView(transactionId);
        requireParked(view);
        switch (action) {
            case RESUME -> {
                if (view.compensationStarted()) {
                    throw new StratumException(ErrorCode.RECOVERY_NOT_ALLOWED, "Compensation of " + view.reference()
                            + " has already begun and can only be completed; use COMPENSATE");
                }
            }
            case COMPENSATE -> {
                if (view.pivotPassed() && !view.compensationStarted()) {
                    throw new StratumException(ErrorCode.RECOVERY_NOT_ALLOWED, view.reference()
                            + " is paid and its stock reserved; it can only be completed, so use RESUME");
                }
            }
            case RETRY_STEP -> throw new StratumException(ErrorCode.INVALID_REQUEST, "Use POST /retry to retry a step");
        }
        return begin(view, Trigger.MANUAL, action, action == Action.COMPENSATE, reason, actorId);
    }

    /**
     * One automatic recovery attempt. Resumes up to {@code max-attempts} times; then compensates if that is still
     * allowed, and otherwise records that an operator must decide.
     */
    public Optional<Accepted> automatic(UUID transactionId) {
        RecoveryView view = execution.recoveryView(transactionId);
        if (view.status() != TransactionStatus.PENDING_RECOVERY) {
            return Optional.empty();
        }
        int done = attempts.automaticCount(transactionId);
        if (done > maxAutomatic) {
            return Optional.empty();
        }
        boolean finalAttempt = done == maxAutomatic;
        if (view.compensationStarted()) {
            return Optional.of(begin(view, Trigger.AUTOMATIC, Action.COMPENSATE, true, autoReason(done, finalAttempt), null));
        }
        if (!finalAttempt) {
            return Optional.of(begin(view, Trigger.AUTOMATIC, Action.RESUME, false, autoReason(done, false), null));
        }
        if (!view.pivotPassed()) {
            return Optional.of(begin(view, Trigger.AUTOMATIC, Action.COMPENSATE, true,
                    "Resumed " + maxAutomatic + " times without success; undoing the completed steps", null));
        }
        attempts.reject(transactionId, Trigger.AUTOMATIC, Action.RESUME, view.status().name(),
                "Automatic recovery exhausted after " + maxAutomatic + " attempts; the order is paid and reserved, so an operator must decide");
        log.error("Transaction {} needs an operator: automatic recovery exhausted past the pivot", view.reference());
        return Optional.empty();
    }

    private Accepted begin(RecoveryView view, Trigger trigger, Action action, boolean compensate, String reason, UUID actorId) {
        UUID attemptId = tx.execute(status -> {
            UUID id = attempts.start(view.id(), trigger, action, view.status().name(), reason, actorId);
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("recoveryAttemptId", id.toString());
            context.put("trigger", trigger.name());
            context.put("action", action.name());
            if (reason != null) {
                context.put("reason", reason);
            }
            if (compensate) {
                execution.beginCompensation(view.id(), context);
            } else {
                execution.beginResume(view.id(), context);
            }
            if (trigger == Trigger.MANUAL) {
                audit.record(actorId, "TRANSACTION_RECOVERY_REQUESTED", "TRANSACTION", view.id().toString(), context);
            }
            // Continue only once the new state is committed and visible to the worker.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executor.execute(() -> run(view.id(), view.reference(), id, compensate));
                }
            });
            return id;
        });
        log.info("Recovery {} of {} started: {} {}", attemptId, view.reference(), trigger, action);
        return new Accepted(view.id(), attemptId, action, view.status());
    }

    private void run(UUID transactionId, String reference, UUID attemptId, boolean compensate) {
        Outcome outcome = Outcome.FAILED;
        try {
            if (saga.continueAfterRecovery(transactionId, compensate)) {
                TransactionStatus end = execution.snapshot(transactionId).status();
                outcome = end == TransactionStatus.COMPLETED || end == TransactionStatus.COMPENSATED ? Outcome.SUCCEEDED : Outcome.FAILED;
                log.info("Recovery {} of {} finished: transaction is {}", attemptId, reference, end);
            }
        } catch (RuntimeException e) {
            log.error("Recovery {} of {} failed", attemptId, reference, e);
        } finally {
            attempts.finish(attemptId, outcome);
        }
    }

    private static void requireParked(RecoveryView view) {
        if (view.status() != TransactionStatus.PENDING_RECOVERY) {
            throw new StratumException(ErrorCode.RECOVERY_NOT_ALLOWED, "Transaction " + view.reference() + " is "
                    + view.status() + "; recovery is possible only from PENDING_RECOVERY");
        }
    }

    private String autoReason(int done, boolean finalAttempt) {
        return "Automatic attempt " + (done + 1) + " of " + (maxAutomatic + 1) + (finalAttempt ? " (final)" : "");
    }
}
