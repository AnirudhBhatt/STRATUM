package com.stratum.auth.security;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Remembers that Redis just failed, so the rate limiter and the token deny-list stop asking it for a few seconds.
 *
 * <p>Both already fail open, but without this pause every request still waited for the Redis command timeout
 * (300 ms) once or twice before failing open: the Redis failure drill measured 0.3 to 0.6 s per request. During a
 * pause they fail open at once; the first request after it tries Redis again.
 */
@Component
class RedisPause {

    static final Duration PAUSE = Duration.ofSeconds(5);
    private static final Logger log = LoggerFactory.getLogger(RedisPause.class);

    // nanoTime values may only be compared by subtraction; starting at "now" means not paused.
    private final AtomicLong pausedUntil = new AtomicLong(System.nanoTime());

    /** True while Redis should not be called. */
    boolean active() {
        return System.nanoTime() - pausedUntil.get() < 0;
    }

    /** Starts a pause after a failed call; logs once per pause rather than once per request. */
    void failed(String what, RuntimeException e) {
        long until = System.nanoTime() + PAUSE.toNanos();
        long previous = pausedUntil.getAndSet(until);
        if (System.nanoTime() - previous >= 0) {
            log.warn("Redis unavailable ({}), failing open without Redis for {} s: {}", what, PAUSE.toSeconds(), e.getMessage());
        }
    }
}
