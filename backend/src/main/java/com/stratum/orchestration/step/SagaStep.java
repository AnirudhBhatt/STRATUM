package com.stratum.orchestration.step;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.orchestration.simulated.ServiceCallException;
import com.stratum.transaction.domain.StepType;

/**
 * One step of the order Saga: a forward action and, if the step is compensable, its semantic undo.
 * Both must be idempotent per transaction, because at-least-once execution can run either twice.
 */
public interface SagaStep {

    StepType type();

    /** Performs the step and returns its output (ids of what it created). */
    JsonNode execute(StepContext context) throws ServiceCallException;

    /** Reverses the step's business effect. Only called for compensable steps that succeeded. */
    default void compensate(StepContext context) throws ServiceCallException {
        throw new UnsupportedOperationException(type() + " is not compensable");
    }
}
