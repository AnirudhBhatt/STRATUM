package com.stratum.analytics.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class ResultCacheTest {

    @Test
    void concurrentCallersShareOneComputation() throws Exception {
        var cache = new ResultCache(Duration.ofSeconds(10));
        var computations = new AtomicInteger();
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> cache.get("k", () -> {
                    computations.incrementAndGet();
                    await(release);
                    return 42;
                })));
            }
            Thread.sleep(100);
            release.countDown();
            for (Future<Integer> f : results) {
                assertThat(f.get()).isEqualTo(42);
            }
        }
        assertThat(computations).hasValue(1);
    }

    @Test
    void failuresAreNotCachedAndZeroTtlDisablesCaching() {
        var cache = new ResultCache(Duration.ofSeconds(10));
        assertThatThrownBy(() -> cache.get("k", () -> { throw new IllegalStateException("db down"); }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(cache.<Integer>get("k", () -> 7)).isEqualTo(7);

        var off = new ResultCache(Duration.ZERO);
        var calls = new AtomicInteger();
        off.get("k", calls::incrementAndGet);
        off.get("k", calls::incrementAndGet);
        assertThat(calls).hasValue(2);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
