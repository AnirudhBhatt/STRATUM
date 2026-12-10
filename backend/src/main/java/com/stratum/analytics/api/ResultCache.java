package com.stratum.analytics.api;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Shares one result of an expensive analytics query among all callers for a short time. Every open console polls
 * the analytics pages every 15 s, and the latency query sorts every completed transaction and step in the window
 * (about 0.4 s at 83,000 transactions, docs/11-performance.md), so without this the database repeats the same
 * work for each viewer. Concurrent callers of a missing key wait for one computation instead of starting their own.
 * A TTL of zero turns caching off.
 */
final class ResultCache {

    private record Entry(long expiresAtNanos, CompletableFuture<Object> value) {
    }

    private static final int MAX_ENTRIES = 256;

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final long ttlNanos;

    ResultCache(Duration ttl) {
        this.ttlNanos = ttl.toNanos();
    }

    @SuppressWarnings("unchecked")
    <T> T get(String key, Supplier<T> compute) {
        if (ttlNanos <= 0) {
            return compute.get();
        }
        long now = System.nanoTime();
        if (entries.size() > MAX_ENTRIES) {
            entries.values().removeIf(e -> now - e.expiresAtNanos() >= 0);
        }
        Entry fresh = new Entry(now + ttlNanos, new CompletableFuture<>());
        Entry current = entries.compute(key, (k, old) -> old != null && now - old.expiresAtNanos() < 0 ? old : fresh);
        if (current == fresh) {
            try {
                fresh.value().complete(compute.get());
            } catch (RuntimeException e) {
                entries.remove(key, fresh);   // never cache a failure
                fresh.value().completeExceptionally(e);
                throw e;
            }
        }
        try {
            return (T) current.value().join();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }
}
