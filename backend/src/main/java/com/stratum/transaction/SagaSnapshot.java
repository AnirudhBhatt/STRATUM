package com.stratum.transaction;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.transaction.domain.Scenario;
import com.stratum.transaction.domain.StepStatus;
import com.stratum.transaction.domain.StepType;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionType;

/** Immutable view of a transaction handed to the orchestration engine; entities never leave the module. */
public record SagaSnapshot(
        UUID id, String reference, TransactionType type, TransactionStatus status, UUID customerId,
        BigDecimal amount, String currency, UUID correlationId, Scenario scenario, JsonNode request,
        List<StepState> steps) {

    public record StepState(StepType type, StepStatus status, boolean compensable, int attempts, JsonNode output) {
    }

    public StepState step(StepType type) {
        return steps.stream().filter(s -> s.type() == type).findFirst().orElseThrow();
    }
}
