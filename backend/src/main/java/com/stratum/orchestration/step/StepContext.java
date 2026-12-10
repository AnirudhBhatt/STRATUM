package com.stratum.orchestration.step;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.transaction.SagaSnapshot;
import com.stratum.transaction.domain.Scenario;

/** Everything a step needs to call its service: the transaction's facts and the current attempt number. */
public record StepContext(
        UUID transactionId, UUID customerId, BigDecimal amount, String currency, Scenario scenario,
        List<Item> items, String paymentTokenRef, int attempt) {

    public record Item(String sku, int quantity) {
    }

    public static StepContext of(SagaSnapshot tx, int attempt) {
        JsonNode request = tx.request();
        List<Item> items = new java.util.ArrayList<>();
        request.path("items").forEach(i -> items.add(new Item(i.path("sku").asText(), i.path("quantity").asInt())));
        return new StepContext(tx.id(), tx.customerId(), tx.amount(), tx.currency(), tx.scenario(), List.copyOf(items),
                request.path("payment").path("tokenRef").asText(), attempt);
    }
}
