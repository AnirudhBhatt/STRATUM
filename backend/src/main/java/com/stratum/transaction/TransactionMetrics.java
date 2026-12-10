package com.stratum.transaction;

import java.time.Duration;

import org.springframework.stereotype.Component;

import com.stratum.common.observability.AfterCommit;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionType;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Business metrics for transactions, counted only after the change committed:
 * <ul>
 *   <li>{@code stratum.transactions.accepted{type}} (not "created": Prometheus reserves the _created suffix)</li>
 *   <li>{@code stratum.transactions.finished{type,status}} and {@code stratum.transaction.duration{type,status}}
 *       for COMPLETED, FAILED and COMPENSATED</li>
 *   <li>{@code stratum.transactions.parked{type}} each time a transaction enters PENDING_RECOVERY</li>
 * </ul>
 */
@Component
class TransactionMetrics {

    private final MeterRegistry registry;

    TransactionMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void created(TransactionType type) {
        AfterCommit.run(() -> Counter.builder("stratum.transactions.accepted").tag("type", type.name())
                .description("Transactions accepted by the API").register(registry).increment());
    }

    void statusChanged(TransactionType type, TransactionStatus status, Duration duration) {
        if (status == TransactionStatus.PENDING_RECOVERY) {
            AfterCommit.run(() -> Counter.builder("stratum.transactions.parked").tag("type", type.name())
                    .description("Transactions moved to PENDING_RECOVERY").register(registry).increment());
        } else if (status.isTerminal()) {
            AfterCommit.run(() -> {
                Counter.builder("stratum.transactions.finished").tag("type", type.name()).tag("status", status.name())
                        .description("Transactions that reached a final state").register(registry).increment();
                if (duration != null) {
                    Timer.builder("stratum.transaction.duration").tag("type", type.name()).tag("status", status.name())
                            .description("Time from first execution to the final state").publishPercentileHistogram()
                            .register(registry).record(duration);
                }
            });
        }
    }
}
