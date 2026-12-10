package com.stratum.event.outbox;

import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

/**
 * Carries a trace across the outbox. The writer stores the current W3C trace context with the row; the relay,
 * possibly seconds later and on another thread, publishes inside a span whose parent is that stored context. The
 * Kafka producer span then joins the original trace and the consumers continue it, so one trace runs from the HTTP
 * request through the relay to every consumer and Saga step.
 *
 * <p>Without a tracer (tracing disabled) both sides do nothing.
 */
@Component
class OutboxTraceContext {

    /** Stored with the row but never copied to the Kafka record: the producer span injects fresh values. */
    static final Set<String> TRACE_HEADERS = Set.of("traceparent", "tracestate", "b3");

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    OutboxTraceContext(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    void addTo(Map<String, String> headers) {
        Tracer t = tracer.getIfAvailable();
        Propagator p = propagator.getIfAvailable();
        if (t == null || p == null) {
            return;
        }
        TraceContext current = t.currentTraceContext().context();
        if (current != null) {
            p.inject(current, headers, Map::put);
        }
    }

    /** Runs {@code work} in a span that continues the trace stored in {@code headers}, if there is one. */
    <T> T continueTrace(Map<String, String> headers, String spanName, Supplier<T> work) {
        Tracer t = tracer.getIfAvailable();
        Propagator p = propagator.getIfAvailable();
        if (t == null || p == null || !headers.containsKey("traceparent")) {
            return work.get();
        }
        Span span = p.extract(headers, Map::get).name(spanName).kind(Span.Kind.PRODUCER).start();
        try (Tracer.SpanInScope scope = t.withSpan(span)) {
            return work.get();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
