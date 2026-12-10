package com.stratum.transaction.domain;

/** Saga steps with the logical service that executes them and whether they can be semantically undone. */
public enum StepType {

    CUSTOMER_VALIDATION("CUSTOMER", false),
    ORDER_CREATION("ORDER", true),
    PAYMENT_AUTHORIZATION("PAYMENT", true),
    INVENTORY_RESERVATION("INVENTORY", true),
    NOTIFICATION("NOTIFICATION", false);

    private final String serviceCode;
    private final boolean compensable;

    StepType(String serviceCode, boolean compensable) {
        this.serviceCode = serviceCode;
        this.compensable = compensable;
    }

    public String serviceCode() {
        return serviceCode;
    }

    public boolean compensable() {
        return compensable;
    }

    /**
     * Steps after the pivot (inventory reservation) only move forward: once goods are reserved and payment is
     * authorized, a failure there is retried or recovered, never answered by undoing the order.
     */
    public boolean afterPivot() {
        return this == NOTIFICATION;
    }
}
