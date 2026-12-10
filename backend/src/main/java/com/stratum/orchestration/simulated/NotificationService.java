package com.stratum.orchestration.simulated;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Records customer notifications, at most one per transaction and template. */
@Service
public class NotificationService {

    public static final String ORDER_CONFIRMED = "ORDER_CONFIRMED";
    public static final String ORDER_CANCELLED = "ORDER_CANCELLED";

    private final NotificationRepository notifications;
    private final CustomerRepository customers;
    private final Clock clock;

    NotificationService(NotificationRepository notifications, CustomerRepository customers, Clock clock) {
        this.notifications = notifications;
        this.customers = customers;
        this.clock = clock;
    }

    @Transactional
    public UUID record(UUID transactionId, UUID customerId, String template) {
        return notifications.findByTransactionIdAndTemplate(transactionId, template)
                .orElseGet(() -> {
                    String recipient = customers.findById(customerId).map(Customer::getEmail).orElse("unknown@example.invalid");
                    return notifications.save(new Notification(transactionId, template, recipient, clock.instant()));
                })
                .getId();
    }
}
