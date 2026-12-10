package com.stratum.auth.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.stratum.auth.SecurityProperties;

/**
 * Access tokens revoked before they expire, kept in Redis only until the tokens would have expired anyway:
 * <ul>
 *   <li>one token, by its {@code jti} (logout);</li>
 *   <li>every token of a user issued before a moment (the user was disabled or their roles changed), so a changed
 *       account cannot keep using permissions baked into an older token. Token issue times have one-second
 *       precision, so a token issued earlier in the same second as the change is not caught.</li>
 * </ul>
 * One Redis round trip per request checks both.
 *
 * <p>If Redis cannot be reached the check fails open: a signed-out token then stays usable for the rest of its
 * lifetime (at most 15 minutes), which is the behaviour without a deny-list. Refusing every request because a cache
 * is down would turn a Redis outage into a full outage.
 */
@Component
public class TokenDenyList {

    private static final Logger log = LoggerFactory.getLogger(TokenDenyList.class);
    private static final String PREFIX = "stratum:revoked-jti:";
    private static final String USER_PREFIX = "stratum:revoked-user:";

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final RedisPause pause;

    private final Duration accessTokenTtl;

    TokenDenyList(StringRedisTemplate redis, Clock clock, RedisPause pause, SecurityProperties properties) {
        this.redis = redis;
        this.clock = clock;
        this.pause = pause;
        this.accessTokenTtl = properties.jwt().accessTokenTtl();
    }

    /** Revokes every access token of the user issued before now. */
    public void revokeUser(UUID userId) {
        long cutoff = clock.instant().toEpochMilli();
        try {
            redis.opsForValue().set(USER_PREFIX + userId, Long.toString(cutoff), accessTokenTtl.plusSeconds(5));
        } catch (RuntimeException e) {
            log.warn("Could not revoke the access tokens of user {} in Redis; they stay valid for up to {}: {}",
                    userId, accessTokenTtl, e.getMessage());
        }
    }

    public void revoke(String tokenId, Instant expiresAt) {
        Duration remaining = Duration.between(clock.instant(), expiresAt);
        if (remaining.isNegative() || remaining.isZero()) {
            return;
        }
        try {
            redis.opsForValue().set(PREFIX + tokenId, "1", remaining.plusSeconds(5));   // small margin for clock skew
        } catch (RuntimeException e) {
            log.warn("Could not record revoked access token {} in Redis; it stays valid until {}: {}", tokenId, expiresAt, e.getMessage());
        }
    }

    public boolean isRevoked(String tokenId, UUID userId, Instant issuedAt) {
        if (pause.active()) {
            return false;
        }
        try {
            List<String> values = redis.opsForValue().multiGet(List.of(PREFIX + tokenId, USER_PREFIX + userId));
            if (values == null) {
                return false;
            }
            if (values.get(0) != null) {
                return true;
            }
            String cutoff = values.get(1);
            return cutoff != null && issuedAt.toEpochMilli() < Long.parseLong(cutoff);
        } catch (RuntimeException e) {
            pause.failed("token deny-list", e);
            return false;
        }
    }
}
