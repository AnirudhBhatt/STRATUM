package com.stratum.orchestration.step;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.simulated.PaymentService;
import com.stratum.transaction.domain.StepType;

@Component
class PaymentAuthorizationStep implements SagaStep {

    private final PaymentService payments;
    private final ObjectMapper json;

    PaymentAuthorizationStep(PaymentService payments, ObjectMapper json) {
        this.payments = payments;
        this.json = json;
    }

    @Override
    public StepType type() {
        return StepType.PAYMENT_AUTHORIZATION;
    }

    @Override
    public JsonNode execute(StepContext context) {
        var authorizationId = payments.authorize(context.transactionId(), context.amount(), context.currency(),
                context.paymentTokenRef(), context.scenario());
        return json.createObjectNode()
                .put("authorizationId", authorizationId.toString())
                .put("amount", context.amount())
                .put("currency", context.currency());
    }

    @Override
    public void compensate(StepContext context) {
        payments.voidAuthorization(context.transactionId(), context.scenario(), context.attempt());
    }
}
