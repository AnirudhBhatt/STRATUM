package com.stratum.transaction.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Transaction lifecycle. The allowed transitions are the single source of truth for the state machine
 * (see docs/03-saga-and-consistency.md); every status change in the system is checked against them.
 */
public enum TransactionStatus {

    CREATED,
    VALIDATING,
    PROCESSING,
    COMPLETED,
    FAILED,
    COMPENSATING,
    COMPENSATED,
    PENDING_RECOVERY;

    private EnumSet<TransactionStatus> allowedTargets;

    static {
        CREATED.allowedTargets = EnumSet.of(VALIDATING);
        VALIDATING.allowedTargets = EnumSet.of(PROCESSING, FAILED, PENDING_RECOVERY);
        PROCESSING.allowedTargets = EnumSet.of(COMPLETED, COMPENSATING, PENDING_RECOVERY);
        COMPENSATING.allowedTargets = EnumSet.of(COMPENSATED, PENDING_RECOVERY);
        PENDING_RECOVERY.allowedTargets = EnumSet.of(VALIDATING, PROCESSING, COMPENSATING);
        COMPLETED.allowedTargets = EnumSet.noneOf(TransactionStatus.class);
        FAILED.allowedTargets = EnumSet.noneOf(TransactionStatus.class);
        COMPENSATED.allowedTargets = EnumSet.noneOf(TransactionStatus.class);
    }

    public boolean canTransitionTo(TransactionStatus target) {
        return allowedTargets.contains(target);
    }

    public Set<TransactionStatus> allowedTargets() {
        return EnumSet.copyOf(allowedTargets);
    }

    public boolean isTerminal() {
        return allowedTargets.isEmpty();
    }

    /** States in which a worker is actively executing; these carry a heartbeat for stall detection. */
    public boolean isInFlight() {
        return this == VALIDATING || this == PROCESSING || this == COMPENSATING;
    }
}
