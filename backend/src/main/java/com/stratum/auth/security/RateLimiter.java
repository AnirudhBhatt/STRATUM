package com.stratum.auth.security;

import java.time.Clock;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Fixed one-minute windows in Redis: one counter per scope, subject and minute, created with a TTL by the first
 * request of the window. INCR and EXPIRE run in one Lua script so a counter can never be left without a TTL.
 * Fails open when Redis is unavailable (rate limiting protects capacity, not correctness).
 */
@Component
class RateLimiter {

    record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    private static final RedisScript<Long> INCREMENT = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return count""", Long.class);
    private static final long WINDOW_MS = 60_000;

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final RedisPause pause;

    RateLimiter(StringRedisTemplate redis, Clock clock, RedisPause pause) {
        this.redis = redis;
        this.clock = clock;
        this.pause = pause;
    }

    Decision check(String scope, String subject, int limit) {
        long now = clock.millis();
        long window = now / WINDOW_MS;
        long retryAfter = Math.max(1, ((window + 1) * WINDOW_MS - now + 999) / 1000);
        if (pause.active()) {
            return new Decision(true, limit, limit, 0);
        }
        try {
            Long count = redis.execute(INCREMENT, List.of("stratum:rl:" + scope + ":" + subject + ":" + window),
                    String.valueOf(WINDOW_MS + 1_000));
            long used = count == null ? 0 : count;
            return new Decision(used <= limit, limit, (int) Math.max(0, limit - used), retryAfter);
        } catch (RuntimeException e) {
            pause.failed("rate limiter", e);
            return new Decision(true, limit, limit, 0);
        }
    }
}
