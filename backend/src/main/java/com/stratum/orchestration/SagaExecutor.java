package com.stratum.orchestration;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.stratum.common.web.CorrelationIdFilter;
import com.stratum.orchestration.simulated.PermanentServiceException;
import com.stratum.orchestration.simulated.ServiceCallException;
import com.stratum.orchestration.simulated.TransientServiceException;
import com.stratum.orchestration.step.SagaStep;
import com.stratum.orchestration.step.StepContext;
import com.stratum.reliability.RetryPolicies;
import com.stratum.reliability.RetryPolicy;
import com.stratum.transaction.SagaSnapshot;
import com.stratum.transaction.TransactionExecutionService;
import com.stratum.transaction.domain.FailureClass;
import com.stratum.transaction.domain.StepStatus;
import com.stratum.transaction.domain.StepType;
import com.stratum.transaction.domain.TransactionStatus;

/**
 * Runs the order Saga for one transaction: forward steps in order, retries for transient failures, and
 * compensation in reverse order after a permanent failure.
 *
 * <p>Execution is at-least-once. Safety comes from three layers: an in-process set that drops duplicate
 * triggers cheaply, the optimistic-locked CREATED → VALIDATING claim that lets exactly one worker proceed
 * across instances, and idempotent steps (unique constraints per transaction) for crashes mid-step.
 *
 * <p>Each step's business effect and its recorded result commit in one database transaction; a failed attempt
 * rolls the effect back and is recorded separately, so the step history shows every attempt.
 */
@Service
public class SagaExecutor {

    private static final Logger log = LoggerFactory.getLogger(SagaExecutor.class);

    private final TransactionExecutionService execution;
    private final Map<StepType, SagaStep> steps;
    private final RetryPolicies retryPolicies;
    private final ServiceGateway gateway;
    private final TransactionTemplate stepTx;
    private final ObservationRegistry observations;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();

    SagaExecutor(TransactionExecutionService execution, List<SagaStep> steps, RetryPolicies retryPolicies,
                 ServiceGateway gateway, PlatformTransactionManager txManager, ObservationRegistry observations) {
        this.observations = observations;
        this.execution = execution;
        this.steps = steps.stream().collect(Collectors.toUnmodifiableMap(SagaStep::type, Function.identity()));
        this.retryPolicies = retryPolicies;
        this.gateway = gateway;
        this.stepTx = new TransactionTemplate(txManager);
    }

    /**
     * Executes a newly created transaction. Safe to call any number of times, from any number of threads.
     *
     * @return true if this call claimed and ran the Saga; false if it was a duplicate trigger
     */
    public boolean run(UUID transactionId) {
        if (!running.add(transactionId)) {
            log.debug("Saga for {} already running on this instance", transactionId);
            return false;
        }
        try {
            SagaSnapshot claimed;
            try {
                claimed = execution.claim(transactionId).orElse(null);
            } catch (ObjectOptimisticLockingFailureException lostRace) {
                log.debug("Another worker claimed {}", transactionId);
                return false;
            }
            if (claimed == null) {
                return false;
            }
            withCorrelation(claimed, () -> forward(claimed));
            return true;
        } finally {
            running.remove(transactionId);
        }
    }

    /**
     * Continues a transaction that recovery has just moved out of PENDING_RECOVERY: forward from the first
     * unfinished step, or compensation of what has succeeded. Returns false if this instance is already running it.
     */
    boolean continueAfterRecovery(UUID transactionId, boolean compensate) {
        if (!running.add(transactionId)) {
            return false;
        }
        try {
            SagaSnapshot tx = execution.snapshot(transactionId);
            withCorrelation(tx, () -> {
                if (compensate) {
                    compensate(transactionId);
                } else {
                    forward(tx);
                }
            });
            return true;
        } finally {
            running.remove(transactionId);
        }
    }

    /** True while this instance is executing the transaction; the stall detector must leave it alone. */
    boolean isRunningHere(UUID transactionId) {
        return running.contains(transactionId);
    }

    private void forward(SagaSnapshot tx) {
        log.info("Saga {} started ({})", tx.reference(), tx.type());
        for (SagaSnapshot.StepState state : tx.steps()) {
            if (state.status() == StepStatus.SKIPPED || state.status() == StepStatus.SUCCEEDED) {
                continue;
            }
            StepType type = state.type();
            StepFailure failure = executeWithRetries(tx, type, state.attempts());
            if (failure != null) {
                TransactionStatus next = execution.stepFailed(tx.id(), type, failure.code(), failure.failureClass(),
                        failure.message(), type.afterPivot());
                log.warn("Saga {} step {} failed ({} {}); transaction is now {}", tx.reference(), type,
                        failure.failureClass(), failure.code(), next);
                if (next == TransactionStatus.COMPENSATING) {
                    compensate(tx.id());
                }
                return;
            }
        }
        execution.complete(tx.id());
        log.info("Saga {} completed", tx.reference());
    }

    private StepFailure executeWithRetries(SagaSnapshot tx, StepType type, int previousAttempts) {
        SagaStep step = steps.get(type);
        RetryPolicy policy = retryPolicies.forService(type.serviceCode());
        for (int tryNo = 1; ; tryNo++) {
            int attempt = previousAttempts + tryNo;
            execution.stepStarted(tx.id(), type);
            RuntimeException transientFailure = observeStep(type, "forward", attempt, () ->
                    stepTx.executeWithoutResult(status -> {
                        var output = gateway.call(type.serviceCode(), policy.timeout(), () -> step.execute(StepContext.of(tx, attempt)));
                        execution.stepSucceeded(tx.id(), type, output);
                    }));
            if (transientFailure == null) {
                return null;
            }
            if (transientFailure instanceof PermanentServiceException e) {
                return new StepFailure(e.code(), FailureClass.PERMANENT, e.getMessage());
            }
            StepFailure failure = classifyTransient(transientFailure, type);
            if (tryNo >= policy.maxAttempts()) {
                return failure.exhausted(tryNo);
            }
            execution.stepAttemptFailed(tx.id(), type, failure.code(), FailureClass.TRANSIENT, failure.message());
            Duration backoff = policy.backoffBeforeRetry(tryNo);
            log.info("Saga {} step {} attempt {} failed transiently ({}); retrying in {} ms",
                    tx.reference(), type, attempt, failure.code(), backoff.toMillis());
            sleep(backoff);
        }
    }

    /**
     * Runs one step attempt as {@code stratum.saga.step{step,direction,outcome}} (timer + span). Returns null on
     * success, or the exception the attempt ended with.
     */
    private RuntimeException observeStep(StepType type, String direction, int attempt, Runnable work) {
        Observation observation = Observation.createNotStarted("stratum.saga.step", observations)
                .contextualName(direction + " " + type.name())
                .lowCardinalityKeyValue("step", type.name())
                .lowCardinalityKeyValue("direction", direction)
                .highCardinalityKeyValue("attempt", String.valueOf(attempt))
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            work.run();
            observation.lowCardinalityKeyValue("outcome", "SUCCEEDED");
            return null;
        } catch (PermanentServiceException e) {
            observation.lowCardinalityKeyValue("outcome", "REJECTED");
            return e;
        } catch (RuntimeException e) {
            observation.lowCardinalityKeyValue("outcome", "FAILED");
            observation.error(e);
            return e;
        } finally {
            observation.stop();
        }
    }

    /**
     * Undoes succeeded compensable steps in reverse order. Stops at the first compensation that cannot be
     * completed and parks the transaction for recovery: later undo steps must not run while an earlier one is
     * unresolved, or the system could, for example, cancel an order whose payment is still authorized.
     */
    void compensate(UUID transactionId) {
        SagaSnapshot tx = execution.snapshot(transactionId);
        List<SagaSnapshot.StepState> toUndo = tx.steps().reversed().stream()
                .filter(SagaSnapshot.StepState::compensable)
                .filter(s -> s.status() == StepStatus.SUCCEEDED || s.status() == StepStatus.COMPENSATING
                        || s.status() == StepStatus.COMPENSATION_FAILED)
                .toList();
        for (SagaSnapshot.StepState state : toUndo) {
            if (!compensateWithRetries(tx, state.type())) {
                log.error("Saga {} compensation of {} failed; transaction parked in PENDING_RECOVERY",
                        tx.reference(), state.type());
                return;
            }
        }
        execution.compensationFinished(transactionId);
        log.info("Saga {} compensated", tx.reference());
    }

    private boolean compensateWithRetries(SagaSnapshot tx, StepType type) {
        SagaStep step = steps.get(type);
        RetryPolicy policy = retryPolicies.forService(type.serviceCode());
        for (int tryNo = 1; ; tryNo++) {
            // The attempt number counts every compensation try of this step, including earlier runs, so a
            // simulated outage can end after a fixed number of tries no matter how recovery was triggered.
            final int attempt = execution.compensationStarted(tx.id(), type);
            RuntimeException e = observeStep(type, "compensate", attempt, () ->
                    stepTx.executeWithoutResult(status -> {
                        gateway.call(type.serviceCode(), policy.timeout(), () -> {
                            step.compensate(StepContext.of(tx, attempt));
                            return null;
                        });
                        execution.stepCompensated(tx.id(), type);
                    }));
            if (e == null) {
                return true;
            }
            // Compensations are retried whatever the failure class: giving up on an undo is never automatic.
            String code = e instanceof ServiceCallException sce ? sce.code() : "UNEXPECTED_ERROR";
            if (!(e instanceof ServiceCallException)) {
                log.error("Unexpected error compensating {} of {}", type, tx.reference(), e);
            }
            if (tryNo >= policy.maxAttempts()) {
                execution.compensationFailed(tx.id(), type, code, e.getMessage());
                return false;
            }
            execution.compensationAttemptFailed(tx.id(), type, code, e.getMessage());
            sleep(policy.backoffBeforeRetry(tryNo));
        }
    }

    private static StepFailure classifyTransient(RuntimeException e, StepType type) {
        if (e instanceof TransientServiceException t) {
            return new StepFailure(t.code(), FailureClass.TRANSIENT, t.getMessage());
        }
        // Anything unexpected (database hiccup, bug) is treated as transient: the step is retried and, if it keeps
        // failing, the transaction is parked for an operator instead of being compensated on a guess.
        log.error("Unexpected error in step {}", type, e);
        return new StepFailure("UNEXPECTED_ERROR", FailureClass.TRANSIENT, "Unexpected error: " + e.getClass().getSimpleName());
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Saga worker interrupted during backoff", e);
        }
    }

    private static void withCorrelation(SagaSnapshot tx, Runnable work) {
        String previous = MDC.get(CorrelationIdFilter.MDC_KEY);
        MDC.put(CorrelationIdFilter.MDC_KEY, tx.correlationId().toString());
        try {
            work.run();
        } finally {
            if (previous == null) {
                MDC.remove(CorrelationIdFilter.MDC_KEY);
            } else {
                MDC.put(CorrelationIdFilter.MDC_KEY, previous);
            }
        }
    }

    private record StepFailure(String code, FailureClass failureClass, String message) {
        StepFailure exhausted(int attempts) {
            return new StepFailure(code, failureClass, message + " (gave up after " + attempts + " attempts)");
        }
    }
}
