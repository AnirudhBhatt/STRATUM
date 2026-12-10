package com.stratum.transaction.domain;

public enum StepStatus {
    PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED, COMPENSATING, COMPENSATED, COMPENSATION_FAILED
}
