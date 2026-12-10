package com.stratum.transaction;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.event.EventType;
import com.stratum.event.outbox.OutboxWriter;
import com.stratum.transaction.domain.FailureClass;
import com.stratum.transaction.domain.StepStatus;
import com.stratum.transaction.domain.StepType;
import com.stratum.transaction.domain.Transaction;
import com.stratum.transaction.domain.TransactionRepository;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionStep;

/**
 * The only way the orchestration engine changes transaction state. Each status change is validated by the
 * state machine, version-checked, audited, and paired with its outbox event in the same database transaction.
 *
 * <p>Methods marked {@link Propagation#MANDATORY} must run inside the caller's transaction so the step's
 * business effect (order row, authorization, reservation) commits atomically with the step result.
 */
@Service
public class TransactionExecutionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionExecutionService.class);

    private final TransactionRepository transactions;
    private final OutboxWriter outbox;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionMetrics metrics;

    TransactionExecutionService(TransactionRepository transactions, OutboxWriter outbox, AuditRecorder audit, Clock clock,
                                TransactionMetrics metrics) {
        this.metrics = metrics;
        this.transactions = transactions;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Claims a CREATED transaction for execution (CREATED → VALIDATING). Returns empty if it was already
     * claimed: a duplicate trigger, or another worker that won the optimistic-lock race.
     */
    @Transactional
    public Optional<SagaSnapshot> claim(UUID transactionId) {
        Transaction tx = load(transactionId);
        if (tx.getStatus() != TransactionStatus.CREATED) {
            log.debug("Transaction {} already claimed ({}); ignoring trigger", tx.getReference(), tx.getStatus());
            return Optional.empty();
        }
        transition(tx, TransactionStatus.VALIDATING, null);
        // Surface a lost version race here (ObjectOptimisticLockingFailureException) rather than at commit.
        transactions.flush();
        return Optional.of(snapshot(tx));
    }

    @Transactional(readOnly = true)
    public SagaSnapshot snapshot(UUID transactionId) {
        return snapshot(load(transactionId));
    }

    @Transactional
    public void stepStarted(UUID transactionId, StepType type) {
        Instant now = clock.instant();
        Transaction tx = load(transactionId);
        tx.step(type).start(now);
        tx.heartbeat(now);
    }

    /** Records success and emits the step's event. Joins the transaction that performed the step's work. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void stepSucceeded(UUID transactionId, StepType type, JsonNode output) {
        Instant now = clock.instant();
        Transaction tx = load(transactionId);
        tx.step(type).succeed(output, now);
        tx.heartbeat(now);
        successEvent(type).ifPresent(event ->
                outbox.append(event, tx.getId(), tx.getCorrelationId(), new TransactionLifecycleEvents.StepSucceeded(type.name(), output)));
        if (type == StepType.CUSTOMER_VALIDATION && tx.getStatus() == TransactionStatus.VALIDATING) {
            transition(tx, TransactionStatus.PROCESSING, null);
            outbox.append(EventType.TRANSACTION_VALIDATED, tx.getId(), tx.getCorrelationId(),
                    new TransactionLifecycleEvents.Validated(tx.getCustomerId()));
        }
    }

    /** Records a failed attempt that will be retried. */
    @Transactional
    public void stepAttemptFailed(UUID transactionId, StepType type, String code, FailureClass failureClass, String message) {
        Instant now = clock.instant();
        Transaction tx = load(transactionId);
        tx.step(type).fail(code, failureClass, message, false, now);
        tx.heartbeat(now);
    }

    /**
     * The step has failed for good. Chooses the transaction's next state:
     * <ul>
     *   <li>validation rejected → FAILED (nothing happened yet, nothing to undo);</li>
     *   <li>permanent failure before the pivot → COMPENSATING;</li>
     *   <li>transient failure with retries exhausted, or any failure after the pivot → PENDING_RECOVERY.</li>
     * </ul>
     * Returns the new status so the engine knows whether to compensate.
     */
    @Transactional
    public TransactionStatus stepFailed(UUID transactionId, StepType type, String code, FailureClass failureClass,
                                        String message, boolean pivotPassed) {
        Instant now = clock.instant();
        Transaction tx = load(transactionId);
        tx.step(type).fail(code, failureClass, message, true, now);
        tx.recordFailure(code, failureClass, message);

        TransactionStatus target;
        if (tx.getStatus() == TransactionStatus.VALIDATING && failureClass == FailureClass.PERMANENT) {
            target = TransactionStatus.FAILED;
        } else if (failureClass == FailureClass.PERMANENT && !pivotPassed) {
            target = TransactionStatus.COMPENSATING;
        } else {
            target = TransactionStatus.PENDING_RECOVERY;
        }
        transition(tx, target, Map.of("step", type.name(), "failureCode", code, "failureClass", failureClass.name()));
        outbox.append(EventType.TRANSACTION_FAILED, tx.getId(), tx.getCorrelationId(), new TransactionLifecycleEvents.Failed(
                type.name(), code, failureClass.name(), target == TransactionStatus.COMPENSATING));
        return target;
    }

    /** Marks the step COMPENSATING and returns its compensation attempt number, counted across all runs. */
    @Transactional
    public int compensationStarted(UUID transactionId, StepType type) {
        Transaction tx = load(transactionId);
        var step = tx.step(type);
        step.startCompensation();
        tx.heartbeat(clock.instant());
        return step.getCompensationAttempts();
    }

    /** Joins the transaction that performed the compensating action. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void stepCompensated(UUID transactionId, StepType type) {
        Instant now = clock.instant();
        Transaction tx = load(transactionId);
        tx.step(type).compensated(now);
        tx.heartbeat(now);
    }

    @Transactional
    public void compensationAttemptFailed(UUID transactionId, StepType type, String code, String message) {
        Transaction tx = load(transactionId);
        tx.step(type).compensationFailed(code, message, false);
        tx.heartbeat(clock.instant());
    }

    /** A compensation could not be completed: park the transaction for recovery and stop compensating. */
    @Transactional
    public void compensationFailed(UUID transactionId, StepType type, String code, String message) {
        Transaction tx = load(transactionId);
        tx.step(type).compensationFailed(code, message, true);
        tx.recordFailure("COMPENSATION_FAILED", FailureClass.TRANSIENT,
                "Compensation of " + type + " failed: " + message);
        transition(tx, TransactionStatus.PENDING_RECOVERY, Map.of("step", type.name(), "failureCode", code));
    }

    @Transactional
    public void compensationFinished(UUID transactionId) {
        Transaction tx = load(transactionId);
        transition(tx, TransactionStatus.COMPENSATED, null);
        List<String> compensated = tx.getSteps().stream()
                .filter(s -> s.getStatus() == StepStatus.COMPENSATED)
                .map(s -> s.getStepType().name())
                .toList();
        outbox.append(EventType.TRANSACTION_COMPENSATED, tx.getId(), tx.getCorrelationId(),
                new TransactionLifecycleEvents.Compensated(compensated, tx.duration(clock.instant()).toMillis()));
    }

    @Transactional
    public void complete(UUID transactionId) {
        Transaction tx = load(transactionId);
        transition(tx, TransactionStatus.COMPLETED, null);
        int retries = tx.getSteps().stream().mapToInt(s -> Math.max(0, s.getAttempts() - 1)).sum();
        outbox.append(EventType.TRANSACTION_COMPLETED, tx.getId(), tx.getCorrelationId(), new TransactionLifecycleEvents.Completed(
                tx.getReference(), tx.getType().name(), tx.duration(clock.instant()).toMillis(), tx.getSteps().size(), retries));
    }

    // ---------------------------------------------------------------------------------------------
    // Stall detection and recovery
    // ---------------------------------------------------------------------------------------------

    /**
     * Parks an in-flight transaction whose heartbeat is older than {@code staleBefore}. Re-checked here under the
     * row's version, so a worker that heart-beats concurrently wins and the transaction is left alone.
     *
     * @return true if the transaction was parked
     */
    @Transactional
    public boolean markStalled(UUID transactionId, Instant staleBefore) {
        Transaction tx = load(transactionId);
        if (!tx.getStatus().isInFlight() || tx.getHeartbeatAt() == null || !tx.getHeartbeatAt().isBefore(staleBefore)) {
            return false;
        }
        TransactionStatus from = tx.getStatus();
        tx.recordFailure("STALLED", FailureClass.TRANSIENT,
                "No progress since " + tx.getHeartbeatAt() + " while " + from + "; the worker is presumed lost");
        transition(tx, TransactionStatus.PENDING_RECOVERY, Map.of("failureCode", "STALLED", "lastHeartbeat", tx.getHeartbeatAt().toString()));
        transactions.flush();
        return true;
    }

    /** What recovery may do with a parked transaction, derived from its steps. */
    @Transactional(readOnly = true)
    public RecoveryView recoveryView(UUID transactionId) {
        Transaction tx = load(transactionId);
        boolean compensationStarted = tx.getSteps().stream().anyMatch(s -> s.getStatus() == StepStatus.COMPENSATING
                || s.getStatus() == StepStatus.COMPENSATED || s.getStatus() == StepStatus.COMPENSATION_FAILED);
        boolean pivotPassed = tx.getSteps().stream().filter(s -> !s.getStepType().afterPivot())
                .allMatch(s -> s.getStatus() == StepStatus.SUCCEEDED || s.getStatus() == StepStatus.SKIPPED);
        return new RecoveryView(tx.getId(), tx.getReference(), tx.getStatus(), tx.getFailureClass(), compensationStarted,
                pivotPassed, tx.getRecoveryAttempts());
    }

    public record RecoveryView(UUID id, String reference, TransactionStatus status, FailureClass failureClass,
                               boolean compensationStarted, boolean pivotPassed, int recoveryAttempts) {
    }

    /**
     * PENDING_RECOVERY → VALIDATING (customer not yet validated) or PROCESSING, to continue forward.
     * Called in the same database transaction that registers the recovery attempt.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void beginResume(UUID transactionId, Map<String, Object> context) {
        Transaction tx = load(transactionId);
        boolean validated = tx.step(StepType.CUSTOMER_VALIDATION).getStatus() == StepStatus.SUCCEEDED;
        tx.incrementRecoveryAttempts();
        tx.clearFailure();
        transition(tx, validated ? TransactionStatus.PROCESSING : TransactionStatus.VALIDATING, context);
        transactions.flush();
    }

    /** PENDING_RECOVERY → COMPENSATING. Called in the same database transaction that registers the recovery attempt. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void beginCompensation(UUID transactionId, Map<String, Object> context) {
        Transaction tx = load(transactionId);
        tx.incrementRecoveryAttempts();
        transition(tx, TransactionStatus.COMPENSATING, context);
        transactions.flush();
    }

    private void transition(Transaction tx, TransactionStatus target, Map<String, Object> context) {
        TransactionStatus from = tx.getStatus();
        tx.transitionTo(target, clock.instant());
        metrics.statusChanged(tx.getType(), target, target.isTerminal() ? tx.duration(clock.instant()) : null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", from.name());
        details.put("to", target.name());
        details.put("reference", tx.getReference());
        if (context != null) {
            details.putAll(context);
        }
        audit.record(null, "TRANSACTION_STATE_CHANGED", "TRANSACTION", tx.getId().toString(), details);
    }

    private static Optional<EventType> successEvent(StepType type) {
        return switch (type) {
            case PAYMENT_AUTHORIZATION -> Optional.of(EventType.PAYMENT_AUTHORIZED);
            case INVENTORY_RESERVATION -> Optional.of(EventType.INVENTORY_RESERVED);
            case CUSTOMER_VALIDATION, ORDER_CREATION, NOTIFICATION -> Optional.empty();
        };
    }

    private Transaction load(UUID id) {
        return transactions.findWithSteps(id).orElseThrow(() -> new ResourceNotFoundException("Transaction", id));
    }

    private static SagaSnapshot snapshot(Transaction tx) {
        return new SagaSnapshot(tx.getId(), tx.getReference(), tx.getType(), tx.getStatus(), tx.getCustomerId(),
                tx.getAmount(), tx.getCurrency(), tx.getCorrelationId(), tx.getScenario(), tx.getRequestPayload(),
                tx.getSteps().stream().map(TransactionExecutionService::stepState).toList());
    }

    private static SagaSnapshot.StepState stepState(TransactionStep s) {
        return new SagaSnapshot.StepState(s.getStepType(), s.getStatus(), s.isCompensable(), s.getAttempts(), s.getOutput());
    }
}
