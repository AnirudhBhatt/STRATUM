package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Simulated Order Service. Both operations are idempotent per transaction: the unique transaction_id on
 * orders means a re-executed step finds the order it already created instead of creating a second one.
 */
@Service
public class OrderService {

    private final OrderRepository orders;
    private final Clock clock;

    OrderService(OrderRepository orders, Clock clock) {
        this.orders = orders;
        this.clock = clock;
    }

    @Transactional
    public UUID create(UUID transactionId, UUID customerId, BigDecimal total, String currency, JsonNode lines) {
        return orders.findByTransactionId(transactionId)
                .orElseGet(() -> orders.save(new Order(transactionId, customerId, total, currency, lines, clock.instant())))
                .getId();
    }

    @Transactional
    public void cancel(UUID transactionId) {
        orders.findByTransactionId(transactionId).ifPresent(order -> order.cancel(clock.instant()));
    }
}
