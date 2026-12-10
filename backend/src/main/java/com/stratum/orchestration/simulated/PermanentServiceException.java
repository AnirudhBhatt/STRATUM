package com.stratum.orchestration.simulated;

/** The service answered and refused (declined card, no stock, suspended customer). Retrying cannot help. */
public final class PermanentServiceException extends ServiceCallException {

    public PermanentServiceException(String serviceCode, String code, String message) {
        super(serviceCode, code, message);
    }
}
