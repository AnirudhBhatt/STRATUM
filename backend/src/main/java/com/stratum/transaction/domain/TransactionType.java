package com.stratum.transaction.domain;

import java.util.List;

/**
 * Business transaction types and their Saga step plans. The plan is copied into transaction_steps when
 * a transaction is created, so later changes to a plan never alter an in-flight Saga.
 */
public enum TransactionType {

    ORDER_FULFILLMENT(List.of(
            StepType.CUSTOMER_VALIDATION,
            StepType.ORDER_CREATION,
            StepType.PAYMENT_AUTHORIZATION,
            StepType.INVENTORY_RESERVATION,
            StepType.NOTIFICATION), false),

    /** Digital goods need no stock, so inventory reservation is planned as SKIPPED. */
    DIGITAL_ORDER(List.of(
            StepType.CUSTOMER_VALIDATION,
            StepType.ORDER_CREATION,
            StepType.PAYMENT_AUTHORIZATION,
            StepType.INVENTORY_RESERVATION,
            StepType.NOTIFICATION), true);

    private final List<StepType> plan;
    private final boolean digitalOnly;

    TransactionType(List<StepType> plan, boolean digitalOnly) {
        this.plan = plan;
        this.digitalOnly = digitalOnly;
    }

    public List<StepType> plan() {
        return plan;
    }

    public boolean requiresDigitalItems() {
        return digitalOnly;
    }

    public boolean skips(StepType step) {
        return digitalOnly && step == StepType.INVENTORY_RESERVATION;
    }
}
