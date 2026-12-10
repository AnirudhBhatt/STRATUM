package com.stratum.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.audit.AuditRecorder;
import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.auth.domain.RefreshToken;
import com.stratum.auth.domain.RefreshTokenRepository;
import com.stratum.auth.domain.User;
import com.stratum.auth.domain.UserRepository;
import com.stratum.auth.security.JwtService;
import com.stratum.auth.security.TokenDenyList;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.common.error.StratumException;
import com.stratum.common.id.Ids;

/**
 * Login, refresh-token rotation and logout.
 *
 * <p>Failure responses are deliberately identical for unknown users, wrong passwords, locked and disabled
 * accounts so the endpoint cannot be used to discover which emails exist. The real reason is audited.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Session(String accessToken, Instant accessTokenExpiresAt, String refreshToken,
                          Instant refreshTokenExpiresAt, AuthenticatedUser user) {
    }

    public record ClientInfo(String ipAddress, String userAgent) {
    }

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TokenDenyList denyList;
    private final AuditRecorder audit;
    private final SecurityProperties properties;
    private final Clock clock;
    /** Hash of a random password, checked when the user does not exist so timing does not reveal it. */
    private final String dummyHash;

    AuthService(UserRepository users, RefreshTokenRepository refreshTokens, PasswordEncoder passwordEncoder,
                JwtService jwtService, TokenDenyList denyList, AuditRecorder audit, SecurityProperties properties, Clock clock) {
        this.denyList = denyList;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional(noRollbackFor = StratumException.class)
    public Session login(String email, String password, ClientInfo client) {
        Instant now = clock.instant();
        User user = users.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (user == null) {
            passwordEncoder.matches(password, dummyHash);
            audit.record(null, "LOGIN_FAILED", "USER", "unknown", Map.of("reason", "UNKNOWN_USER"), client.ipAddress());
            throw invalidCredentials();
        }
        if (!user.isEnabled() || user.isLocked(now)) {
            passwordEncoder.matches(password, dummyHash);
            audit.record(user.getId(), "LOGIN_FAILED", "USER", user.getId().toString(),
                    Map.of("reason", user.isEnabled() ? "LOCKED" : "DISABLED"), client.ipAddress());
            throw invalidCredentials();
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            var login = properties.login();
            boolean locked = user.registerFailedLogin(login.maxFailedAttempts(), login.lockoutDuration(), now);
            audit.record(user.getId(), locked ? "ACCOUNT_LOCKED" : "LOGIN_FAILED", "USER", user.getId().toString(),
                    Map.of("reason", "BAD_PASSWORD"), client.ipAddress());
            if (locked) {
                log.warn("Account {} locked after repeated failed logins", user.getId());
            }
            throw invalidCredentials();
        }

        user.registerSuccessfulLogin(now);
        audit.record(user.getId(), "LOGIN_SUCCEEDED", "USER", user.getId().toString(), Map.of(), client.ipAddress());
        return openSession(user, Ids.uuidV7(), client, now).session();
    }

    /** Rotates the refresh token. Presenting an already-rotated token revokes every token of that login. */
    @Transactional(noRollbackFor = StratumException.class)
    public Session refresh(String presentedToken, ClientInfo client) {
        Instant now = clock.instant();
        RefreshToken current = refreshTokens.findByTokenHashForUpdate(hash(presentedToken))
                .orElseThrow(AuthService::invalidRefresh);
        if (current.isRevoked()) {
            int revoked = refreshTokens.revokeFamily(current.getFamilyId(), now);
            audit.record(current.getUserId(), "REFRESH_TOKEN_REUSE_DETECTED", "USER", current.getUserId().toString(),
                    Map.of("familyId", current.getFamilyId().toString(), "revokedTokens", revoked), client.ipAddress());
            log.warn("Refresh token reuse detected for user {}; family revoked", current.getUserId());
            throw invalidRefresh();
        }
        if (current.isExpired(now)) {
            throw invalidRefresh();
        }
        User user = users.findById(current.getUserId()).filter(User::isEnabled).orElseThrow(AuthService::invalidRefresh);
        Issued next = openSession(user, current.getFamilyId(), client, now);
        current.rotateTo(next.token(), now);
        return next.session();
    }

    @Transactional
    /**
     * Revokes the refresh-token family and, if the caller presented its access token, puts that token on the
     * deny-list until it expires so it stops working at once.
     */
    public void logout(String presentedToken, String accessToken, ClientInfo client) {
        if (accessToken != null) {
            jwtService.verifyToken(accessToken).ifPresent(t -> denyList.revoke(t.tokenId(), t.expiresAt()));
        }
        if (presentedToken == null) {
            return;
        }
        refreshTokens.findByTokenHash(hash(presentedToken)).ifPresent(token -> {
            refreshTokens.revokeFamily(token.getFamilyId(), clock.instant());
            audit.record(token.getUserId(), "LOGOUT", "USER", token.getUserId().toString(), Map.of(), client.ipAddress());
        });
    }

    @Transactional(readOnly = true)
    public AuthenticatedUser currentUser(UUID userId) {
        return users.findById(userId).map(User::toAuthenticatedUser)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));
    }

    private record Issued(Session session, RefreshToken token) {
    }

    private Issued openSession(User user, UUID familyId, ClientInfo client, Instant now) {
        AuthenticatedUser principal = user.toAuthenticatedUser();
        var access = jwtService.issue(principal);
        String refreshValue = newOpaqueToken();
        Instant refreshExpiry = now.plus(properties.refreshToken().ttl());
        RefreshToken token = refreshTokens.save(new RefreshToken(user.getId(), familyId, hash(refreshValue), now,
                refreshExpiry, client.userAgent(), client.ipAddress()));
        return new Issued(new Session(access.value(), access.expiresAt(), refreshValue, refreshExpiry, principal), token);
    }

    private static String newOpaqueToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static StratumException invalidCredentials() {
        return new StratumException(ErrorCode.INVALID_CREDENTIALS, "Email or password is incorrect");
    }

    private static StratumException invalidRefresh() {
        return new StratumException(ErrorCode.INVALID_REFRESH_TOKEN, "Your session has ended. Sign in again.");
    }
}
