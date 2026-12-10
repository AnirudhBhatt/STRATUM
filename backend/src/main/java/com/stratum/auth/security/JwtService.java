package com.stratum.auth.security;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import org.springframework.stereotype.Service;

import com.stratum.auth.SecurityProperties;
import com.stratum.auth.api.AuthenticatedUser;

/** Issues and verifies short-lived HS256 access tokens. */
@Service
public class JwtService {

    public record IssuedToken(String value, String tokenId, Instant expiresAt) {
    }

    private static final String AUDIENCE = "stratum-api";
    private static final String ISSUED_AT_MS = "iat_ms";

    private final SecretKey key;
    private final SecurityProperties.Jwt properties;
    private final Clock clock;

    JwtService(SecurityProperties properties, Clock clock) {
        this.properties = properties.jwt();
        this.key = Keys.hmacShaKeyFor(this.properties.secret().getBytes(StandardCharsets.UTF_8));
        this.clock = clock;
    }

    public IssuedToken issue(AuthenticatedUser user) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.accessTokenTtl());
        String tokenId = UUID.randomUUID().toString();
        String value = Jwts.builder()
                .id(tokenId)
                .issuer(properties.issuer())
                .audience().add(AUDIENCE).and()
                .subject(user.id().toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .claim("email", user.email())
                .claim("name", user.displayName())
                .claim("roles", List.copyOf(user.roles()))
                .claim("permissions", List.copyOf(user.permissions()))
                .claim(ISSUED_AT_MS, now.toEpochMilli())   // iat has whole seconds; revocation needs milliseconds
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        return new IssuedToken(value, tokenId, expiresAt);
    }

    /** A token that passed signature, issuer, audience and expiry checks. */
    public record VerifiedToken(AuthenticatedUser user, String tokenId, Instant issuedAt, Instant expiresAt) {
    }

    /** Returns the user for a valid token; empty for any invalid, expired or foreign token. */
    public Optional<AuthenticatedUser> verify(String token) {
        return verifyToken(token).map(VerifiedToken::user);
    }

    public Optional<VerifiedToken> verifyToken(String token) {
        try {
            var claims = Jwts.parser()
                    .verifyWith(key)
                    .requireIssuer(properties.issuer())
                    .requireAudience(AUDIENCE)
                    .clock(() -> Date.from(clock.instant()))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            var user = new AuthenticatedUser(
                    UUID.fromString(claims.getSubject()),
                    claims.get("email", String.class),
                    claims.get("name", String.class),
                    new HashSet<>(stringList(claims.get("roles"))),
                    new HashSet<>(stringList(claims.get("permissions"))));
            if (claims.getId() == null || claims.getIssuedAt() == null) {
                return Optional.empty();   // every token this service issues has both; revocation needs them
            }
            Long issuedAtMs = claims.get(ISSUED_AT_MS, Long.class);
            Instant issuedAt = issuedAtMs != null ? Instant.ofEpochMilli(issuedAtMs) : claims.getIssuedAt().toInstant();
            return Optional.of(new VerifiedToken(user, claims.getId(), issuedAt, claims.getExpiration().toInstant()));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}
