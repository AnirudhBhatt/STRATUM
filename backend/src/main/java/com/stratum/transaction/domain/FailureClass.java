package com.stratum.transaction.domain;

/** Transient failures may succeed on retry; permanent ones never will and are not retried. */
public enum FailureClass {
    TRANSIENT, PERMANENT
}
