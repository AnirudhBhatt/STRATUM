package com.stratum.transaction.domain;

/**
 * Demonstration fault scenarios an operator can attach to a transaction. They only shape the behaviour of
 * simulated services; they are labelled in the UI and recorded on the transaction.
 */
public enum Scenario {
    PAYMENT_DECLINED,
    INVENTORY_FAILURE,
    COMPENSATION_FAILURE,
    SLOW_PAYMENT,
    TRANSIENT_INVENTORY_OUTAGE
}
