package com.stratum.orchestration.step;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.orchestration.simulated.NotificationService;
import com.stratum.transaction.domain.StepType;

/** Runs after the pivot: it is retried until it succeeds and is never a reason to undo a paid, reserved order. */
@Component
class NotificationStep implements SagaStep {

    private final NotificationService notifications;
    private final ObjectMapper json;

    NotificationStep(NotificationService notifications, ObjectMapper json) {
        this.notifications = notifications;
        this.json = json;
    }

    @Override
    public StepType type() {
        return StepType.NOTIFICATION;
    }

    @Override
    public JsonNode execute(StepContext context) {
        var id = notifications.record(context.transactionId(), context.customerId(), NotificationService.ORDER_CONFIRMED);
        return json.createObjectNode().put("notificationId", id.toString()).put("template", NotificationService.ORDER_CONFIRMED);
    }
}
