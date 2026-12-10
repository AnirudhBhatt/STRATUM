package com.stratum.common.error;

/**
 * Base for expected business failures. Carries an {@link ErrorCode} that maps to an HTTP status and
 * a problem type. The detail must be safe to show to API clients.
 */
public class StratumException extends RuntimeException {

    private final ErrorCode code;

    public StratumException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
