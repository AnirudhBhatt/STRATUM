package com.stratum.transaction;

import java.math.BigDecimal;
import java.util.UUID;

/** Payload of {@code transaction.created} (v1). */
public record TransactionCreatedEvent(
        String reference, String type, UUID customerId, BigDecimal amount, String currency, int itemCount, String scenario) {
}
