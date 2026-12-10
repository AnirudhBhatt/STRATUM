package com.stratum.transaction.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.transaction.domain.FailureClass;
import com.stratum.transaction.domain.Scenario;
import com.stratum.transaction.domain.StepStatus;
import com.stratum.transaction.domain.StepType;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionType;

/** Response shapes for the transaction API. */
public final class TransactionViews {

    private TransactionViews() {
    }

    public record Failure(String code, FailureClass failureClass, String message) {
    }

    public record Summary(
            UUID id, String reference, TransactionType type, TransactionStatus status,
            String customerRef, BigDecimal amount, String currency,
            Instant createdAt, Instant updatedAt, Long durationMs, long stepCount,
            Failure failure, Scenario scenario) {
    }

    public record Step(
            int sequence, StepType stepType, String serviceCode, StepStatus status, boolean compensable,
            int attempts, Instant startedAt, Instant completedAt, Long durationMs,
            Failure failure, int compensationAttempts, Instant compensatedAt, JsonNode output) {
    }

    public record Detail(
            UUID id, String reference, TransactionType type, TransactionStatus status,
            String customerRef, String customerName, BigDecimal amount, String currency,
            UUID correlationId, Scenario scenario, JsonNode request,
            Instant createdAt, Instant updatedAt, Instant startedAt, Instant completedAt, Long durationMs,
            int recoveryAttempts, Failure failure, List<TransactionStatus> allowedTransitions, List<Step> steps) {
    }

    /** One entry of the merged execution timeline, oldest first. */
    public record TimelineEntry(Instant at, String kind, String title, String detail, String status) {
    }
}
