package com.stratum.orchestration.simulated;

/**
 * Failure reported by a (simulated) downstream service. The sealed hierarchy forces every caller to decide
 * between the two cases that matter for a Saga: retry it, or give up and compensate.
 */
public abstract sealed class ServiceCallException extends RuntimeException
        permits TransientServiceException, PermanentServiceException {

    private final String serviceCode;
    private final String code;

    protected ServiceCallException(String serviceCode, String code, String message) {
        super(message);
        this.serviceCode = serviceCode;
        this.code = code;
    }

    public String serviceCode() {
        return serviceCode;
    }

    /** Stable failure code, e.g. PAYMENT_DECLINED. */
    public String code() {
        return code;
    }
}
