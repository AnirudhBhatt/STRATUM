package com.stratum.common.error;

import org.springframework.http.HttpStatus;

/** Stable, documented error codes. The code is the contract; titles and details may evolve. */
public enum ErrorCode {

    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Invalid request"),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "Malformed request body"),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Validation failed"),
    AUTHENTICATION_REQUIRED(HttpStatus.UNAUTHORIZED, "Authentication required"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid credentials"),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Session expired"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "Access denied"),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "Resource not found"),
    ILLEGAL_STATE_TRANSITION(HttpStatus.CONFLICT, "Illegal state transition"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Concurrent modification"),
    EMAIL_IN_USE(HttpStatus.CONFLICT, "Email already in use"),
    SELF_LOCKOUT(HttpStatus.CONFLICT, "You cannot remove your own administration access"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_ENTITY, "Idempotency key reused with a different request"),
    UNKNOWN_CUSTOMER(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown customer"),
    UNKNOWN_PRODUCT(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown product"),
    UNSUPPORTED_ITEMS(HttpStatus.UNPROCESSABLE_ENTITY, "Items not allowed for this transaction type"),
    RECOVERY_NOT_ALLOWED(HttpStatus.CONFLICT, "Recovery not allowed in the current state"),
    RECOVERY_IN_PROGRESS(HttpStatus.CONFLICT, "A recovery is already in progress"),
    PERMANENT_FAILURE(HttpStatus.UNPROCESSABLE_ENTITY, "Permanent failures cannot be retried"),
    SERVICE_NOT_SIMULATED(HttpStatus.UNPROCESSABLE_ENTITY, "Fault profiles apply only to simulated services"),
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "Request body too large"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),
    DATABASE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Temporarily unavailable"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");

    private final HttpStatus status;
    private final String title;

    ErrorCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** URI identifying the problem type, as RFC 9457 recommends. */
    public String typeUri() {
        return "https://stratum.dev/problems/" + name().toLowerCase().replace('_', '-');
    }
}
