package com.stratum.transaction;

import java.util.UUID;

/** In-process notification that a transaction was created; delivered to listeners after commit. */
public record TransactionCreated(UUID transactionId) {
}
