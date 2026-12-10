package com.stratum.transaction;

import java.util.List;
import java.util.UUID;

/** Payloads (v1) of the lifecycle events emitted while a Saga runs. */
public final class TransactionLifecycleEvents {

    private TransactionLifecycleEvents() {
    }

    public record Validated(UUID customerId) {
    }

    public record StepSucceeded(String stepType, Object output) {
    }

    public record Completed(String reference, String type, long durationMs, int stepCount, int retryCount) {
    }

    public record Failed(String failedStep, String failureCode, String failureClass, boolean willCompensate) {
    }

    public record Compensated(List<String> compensatedSteps, long durationMs) {
    }
}
