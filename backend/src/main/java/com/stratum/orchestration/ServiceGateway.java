package com.stratum.orchestration;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.stratum.orchestration.simulated.PermanentServiceException;
import com.stratum.orchestration.simulated.TransientServiceException;
import com.stratum.reliability.FaultProfile;
import com.stratum.reliability.ServiceMetrics;
import com.stratum.reliability.ServiceRegistry;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * Every Saga call to a logical service goes through here. In order, a call:
 * <ol>
 *   <li>is refused at once if the service's circuit breaker is open (CIRCUIT_OPEN);</li>
 *   <li>is refused at once if the service's bulkhead is full (BULKHEAD_FULL);</li>
 *   <li>gets the service's fault profile applied (injected latency, injected 503, or outage);</li>
 *   <li>runs, and fails as TIMEOUT if it took longer than the service's call timeout.</li>
 * </ol>
 * Every outcome is timed into {@link ServiceMetrics}, which feeds the health snapshots.
 *
 * <p>The timeout is a deadline checked by the caller, not a thread interrupt. A step's business effect must commit
 * in the same database transaction as its recorded result, which ties the call to the caller's thread; moving it to
 * another thread (as Resilience4j's TimeLimiter does) would break that. A call that overruns is therefore treated
 * as failed and its transaction rolled back, exactly what a client that gave up waiting would assume. Injected
 * latency that exceeds the timeout is cut short at the timeout.
 *
 * <p>Business rejections ({@link PermanentServiceException}) mean the service answered correctly: they count as
 * successes for the circuit breaker and as answered calls for health.
 */
@Component
public class ServiceGateway {

    private static final Logger log = LoggerFactory.getLogger(ServiceGateway.class);

    private final CircuitBreakerRegistry breakers;
    private final BulkheadRegistry bulkheads;
    private final ServiceRegistry registry;
    private final ServiceMetrics metrics;
    private final Map<String, Boolean> listening = new ConcurrentHashMap<>();
    private final ObservationRegistry observations;

    ServiceGateway(ServiceRegistry registry, ServiceMetrics metrics, MeterRegistry meterRegistry,
                   ObservationRegistry observations,
                   @Value("${stratum.resilience.circuit-breaker.failure-rate-threshold}") float failureRateThreshold,
                   @Value("${stratum.resilience.circuit-breaker.sliding-window-size}") int slidingWindowSize,
                   @Value("${stratum.resilience.circuit-breaker.minimum-number-of-calls}") int minimumCalls,
                   @Value("${stratum.resilience.circuit-breaker.wait-in-open-state}") Duration waitInOpen,
                   @Value("${stratum.resilience.circuit-breaker.permitted-calls-in-half-open-state}") int halfOpenCalls,
                   @Value("${stratum.resilience.bulkhead.max-concurrent-calls}") int maxConcurrentCalls) {
        this.registry = registry;
        this.metrics = metrics;
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .failureRateThreshold(failureRateThreshold)
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(minimumCalls)
                .waitDurationInOpenState(waitInOpen)
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                .build());
        this.bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .maxWaitDuration(Duration.ZERO)
                .build());
        this.observations = observations;
        // resilience4j_circuitbreaker_state, _calls, _failure_rate and resilience4j_bulkhead_* per service
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meterRegistry);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meterRegistry);
    }

    /**
     * Calls a service. Observed as {@code stratum.service.call{service,outcome,code}}: a timer metric and a span
     * (outcome ANSWERED, REJECTED for business rejections, FAILED otherwise).
     */
    public <T> T call(String serviceCode, Duration timeout, Supplier<T> call) {
        Observation observation = Observation.createNotStarted("stratum.service.call", observations)
                .contextualName("call " + serviceCode)
                .lowCardinalityKeyValue("service", serviceCode)
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            T result = guardedCall(serviceCode, timeout, call);
            observation.lowCardinalityKeyValue("outcome", "ANSWERED").lowCardinalityKeyValue("code", "OK");
            return result;
        } catch (PermanentServiceException e) {
            observation.lowCardinalityKeyValue("outcome", "REJECTED").lowCardinalityKeyValue("code", e.code());
            throw e;
        } catch (RuntimeException e) {
            observation.lowCardinalityKeyValue("outcome", "FAILED")
                    .lowCardinalityKeyValue("code", e instanceof TransientServiceException t ? t.code() : "UNEXPECTED_ERROR");
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private <T> T guardedCall(String serviceCode, Duration timeout, Supplier<T> call) {
        CircuitBreaker breaker = breaker(serviceCode);
        if (!breaker.tryAcquirePermission()) {
            metrics.record(serviceCode, 0, ServiceMetrics.Outcome.FAILED);
            throw new TransientServiceException(serviceCode, "CIRCUIT_OPEN",
                    serviceCode + " circuit is open after repeated failures; call not attempted");
        }
        Bulkhead bulkhead = bulkheads.bulkhead(serviceCode);
        if (!bulkhead.tryAcquirePermission()) {
            breaker.releasePermission();
            metrics.record(serviceCode, 0, ServiceMetrics.Outcome.FAILED);
            throw new TransientServiceException(serviceCode, "BULKHEAD_FULL",
                    serviceCode + " already has " + bulkhead.getBulkheadConfig().getMaxConcurrentCalls() + " calls in flight");
        }
        long start = System.nanoTime();
        try {
            applyFaultProfile(serviceCode, registry.faultProfile(serviceCode), timeout);
            T result = call.get();
            long elapsed = System.nanoTime() - start;
            if (elapsed > timeout.toNanos()) {
                throw new TransientServiceException(serviceCode, "TIMEOUT",
                        serviceCode + " answered after " + TimeUnit.NANOSECONDS.toMillis(elapsed) + " ms; timeout is " + timeout.toMillis() + " ms");
            }
            succeeded(serviceCode, breaker, elapsed);
            return result;
        } catch (PermanentServiceException rejection) {
            succeeded(serviceCode, breaker, System.nanoTime() - start);
            throw rejection;
        } catch (RuntimeException failure) {
            long elapsed = System.nanoTime() - start;
            breaker.onError(elapsed, TimeUnit.NANOSECONDS, failure);
            metrics.record(serviceCode, elapsed, ServiceMetrics.Outcome.FAILED);
            throw failure;
        } finally {
            bulkhead.onComplete();
        }
    }

    /** Closes a service's breaker and clears its statistics (used after a rehearsal, and by tests). */
    public void resetCircuit(String serviceCode) {
        breaker(serviceCode).reset();
        metrics.circuitState(serviceCode, CircuitBreaker.State.CLOSED.name());
    }

    /** Current breaker state, for the services API and health snapshots. */
    public String circuitState(String serviceCode) {
        return breaker(serviceCode).getState().name();
    }

    private void succeeded(String serviceCode, CircuitBreaker breaker, long elapsed) {
        breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
        metrics.record(serviceCode, elapsed, ServiceMetrics.Outcome.ANSWERED);
    }

    private static void applyFaultProfile(String serviceCode, FaultProfile profile, Duration timeout) {
        switch (profile.mode()) {
            case NORMAL -> { }
            case DOWN -> throw new TransientServiceException(serviceCode, "SERVICE_UNAVAILABLE",
                    serviceCode + " is DOWN (simulated outage set by an operator)");
            case DEGRADED -> {
                int jitter = profile.effectiveJitterMs();
                long latency = Math.max(0, profile.effectiveLatencyMs()
                        + (jitter == 0 ? 0 : ThreadLocalRandom.current().nextInt(-jitter, jitter + 1)));
                if (latency >= timeout.toMillis()) {
                    pause(serviceCode, timeout.toMillis());
                    throw new TransientServiceException(serviceCode, "TIMEOUT",
                            serviceCode + " did not answer within " + timeout.toMillis() + " ms (simulated latency " + latency + " ms)");
                }
                pause(serviceCode, latency);
                if (ThreadLocalRandom.current().nextDouble() < profile.effectiveErrorRate()) {
                    throw new TransientServiceException(serviceCode, "SIMULATED_FAULT",
                            serviceCode + " answered 503 (simulated, error rate " + profile.effectiveErrorRate() + ")");
                }
            }
        }
    }

    private CircuitBreaker breaker(String serviceCode) {
        CircuitBreaker breaker = breakers.circuitBreaker(serviceCode);
        if (listening.putIfAbsent(serviceCode, Boolean.TRUE) == null) {
            breaker.getEventPublisher().onStateTransition(event -> {
                log.warn("Circuit breaker {}: {}", serviceCode, event.getStateTransition());
                metrics.circuitState(serviceCode, event.getStateTransition().getToState().name());
            });
        }
        return breaker;
    }

    private static void pause(String serviceCode, long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransientServiceException(serviceCode, "INTERRUPTED", "Call to " + serviceCode + " interrupted");
        }
    }
}
