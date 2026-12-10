package com.stratum.orchestration.step;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.simulated.OrderService;
import com.stratum.transaction.domain.StepType;

@Component
class OrderCreationStep implements SagaStep {

    private final OrderService orders;
    private final ObjectMapper json;

    OrderCreationStep(OrderService orders, ObjectMapper json) {
        this.orders = orders;
        this.json = json;
    }

    @Override
    public StepType type() {
        return StepType.ORDER_CREATION;
    }

    @Override
    public JsonNode execute(StepContext context) {
        var orderId = orders.create(context.transactionId(), context.customerId(), context.amount(), context.currency(),
                json.valueToTree(context.items()));
        return json.createObjectNode().put("orderId", orderId.toString());
    }

    @Override
    public void compensate(StepContext context) {
        orders.cancel(context.transactionId());
    }
}
