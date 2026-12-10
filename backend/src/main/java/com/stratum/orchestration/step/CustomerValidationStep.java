package com.stratum.orchestration.step;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.simulated.CustomerService;
import com.stratum.transaction.domain.StepType;

@Component
class CustomerValidationStep implements SagaStep {

    private final CustomerService customers;
    private final ObjectMapper json;

    CustomerValidationStep(CustomerService customers, ObjectMapper json) {
        this.customers = customers;
        this.json = json;
    }

    @Override
    public StepType type() {
        return StepType.CUSTOMER_VALIDATION;
    }

    @Override
    public JsonNode execute(StepContext context) {
        var result = customers.validate(context.customerId(), context.amount());
        return json.createObjectNode()
                .put("customerRef", result.customerRef())
                .put("customerStatus", result.status());
    }
}
