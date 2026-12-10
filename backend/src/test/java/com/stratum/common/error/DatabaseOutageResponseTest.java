package com.stratum.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.CannotCreateTransactionException;

/** A database outage is answered with a quick 503 that names no internals (found by the failure drills). */
class DatabaseOutageResponseTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void lostConnectionsBecome503WithRetryAfter() {
        var request = new MockHttpServletRequest("GET", "/api/v1/transactions");
        for (Exception outage : new Exception[] {
                new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection; HikariPool-1 - Connection is not available"),
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction")}) {
            var response = handler.handleDatabaseUnavailable(outage, request);

            assertThat(response.getStatusCode().value()).isEqualTo(503);
            assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            var body = response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.getProperties()).containsEntry("code", "DATABASE_UNAVAILABLE").containsKey("correlationId");
            assertThat(body.getDetail()).doesNotContain("Hikari").doesNotContain("JPA").doesNotContain("JDBC");
        }
    }
}
