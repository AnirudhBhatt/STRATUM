package com.stratum.orchestration.step;

import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.simulated.Catalog;
import com.stratum.orchestration.simulated.InventoryService;
import com.stratum.transaction.domain.StepType;

@Component
class InventoryReservationStep implements SagaStep {

    private final InventoryService inventory;
    private final Catalog catalog;
    private final ObjectMapper json;

    InventoryReservationStep(InventoryService inventory, Catalog catalog, ObjectMapper json) {
        this.inventory = inventory;
        this.catalog = catalog;
        this.json = json;
    }

    @Override
    public StepType type() {
        return StepType.INVENTORY_RESERVATION;
    }

    @Override
    public JsonNode execute(StepContext context) {
        var products = catalog.productsBySku(context.items().stream().map(StepContext.Item::sku).toList());
        List<InventoryService.Line> lines = context.items().stream()
                .map(i -> new InventoryService.Line(i.sku(), products.get(i.sku()).id(), i.quantity()))
                .toList();
        var reservationIds = inventory.reserve(context.transactionId(), lines, context.scenario(), context.attempt());
        var output = json.createObjectNode();
        output.putArray("reservations").addAll(context.items().stream()
                .map(i -> (JsonNode) json.createObjectNode().put("sku", i.sku()).put("quantity", i.quantity()))
                .toList());
        output.put("reservationCount", reservationIds.size());
        return output;
    }

    @Override
    public void compensate(StepContext context) {
        inventory.release(context.transactionId());
    }
}
