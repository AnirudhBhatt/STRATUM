package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.transaction.domain.Scenario;

/**
 * Simulated Payment Service. Uses synthetic tokens only; it never sees card data and never contacts a processor.
 * <ul>
 *   <li>{@code tok_sim_declined} is always declined (permanent);</li>
 *   <li>scenario PAYMENT_DECLINED declines any token;</li>
 *   <li>scenario SLOW_PAYMENT answers after a delay;</li>
 *   <li>scenario COMPENSATION_FAILURE: the processor does not answer the first {@value #VOID_OUTAGE_ATTEMPTS} void
 *       requests (the Saga's own tries with the default retry policy), so the transaction is parked; any later
 *       recovery attempt finds the processor back and finishes the undo.</li>
 * </ul>
 */
@Service
public class PaymentService {

    static final String SERVICE = "PAYMENT";
    static final Duration SLOW_RESPONSE = Duration.ofMillis(1500);
    static final int VOID_OUTAGE_ATTEMPTS = 3;

    private final PaymentAuthorizationRepository authorizations;
    private final Clock clock;

    PaymentService(PaymentAuthorizationRepository authorizations, Clock clock) {
        this.authorizations = authorizations;
        this.clock = clock;
    }

    @Transactional
    public UUID authorize(UUID transactionId, BigDecimal amount, String currency, String tokenRef, Scenario scenario) {
        var existing = authorizations.findByTransactionId(transactionId);
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        if (scenario == Scenario.SLOW_PAYMENT) {
            pause(SLOW_RESPONSE);
        }
        if (scenario == Scenario.PAYMENT_DECLINED || "tok_sim_declined".equals(tokenRef)) {
            throw new PermanentServiceException(SERVICE, "PAYMENT_DECLINED", "The simulated issuer declined the payment");
        }
        return authorizations.save(new PaymentAuthorization(transactionId, amount, currency, tokenRef, clock.instant())).getId();
    }

    @Transactional
    public void voidAuthorization(UUID transactionId, Scenario scenario, int attempt) {
        if (scenario == Scenario.COMPENSATION_FAILURE && attempt <= VOID_OUTAGE_ATTEMPTS) {
            throw new TransientServiceException(SERVICE, "PAYMENT_GATEWAY_UNAVAILABLE",
                    "Simulated processor did not respond to the void request (attempt " + attempt + ")");
        }
        authorizations.findByTransactionId(transactionId).ifPresent(a -> a.voidAuthorization(clock.instant()));
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransientServiceException(SERVICE, "INTERRUPTED", "Payment call interrupted");
        }
    }
}
