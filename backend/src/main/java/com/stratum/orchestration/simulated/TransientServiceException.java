package com.stratum.orchestration.simulated;

/** The service could not answer now (timeout, unavailable, circuit open). Retrying later may succeed. */
public final class TransientServiceException extends ServiceCallException {

    public TransientServiceException(String serviceCode, String code, String message) {
        super(serviceCode, code, message);
    }
}
