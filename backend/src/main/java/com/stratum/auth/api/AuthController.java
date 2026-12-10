package com.stratum.auth.api;

import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.AuthService;
import com.stratum.auth.SecurityProperties;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

/**
 * Session endpoints. The access token is returned in the body and kept in memory by the SPA; the refresh token
 * lives only in an HttpOnly cookie that scripts cannot read and that is sent only to /api/v1/auth.
 */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    static final String REFRESH_COOKIE = "stratum_refresh";
    private static final String COOKIE_PATH = "/api/v1/auth";

    record LoginRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 200) String password) {
    }

    record SessionResponse(String accessToken, String tokenType, long expiresIn, Instant expiresAt, AuthenticatedUser user) {
    }

    private final AuthService authService;
    private final SecurityProperties properties;

    AuthController(AuthService authService, SecurityProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    @PostMapping("/login")
    ResponseEntity<SessionResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return withSession(authService.login(request.email(), request.password(), clientInfo(http)));
    }

    @PostMapping("/refresh")
    ResponseEntity<SessionResponse> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
                                            HttpServletRequest http) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new StratumException(ErrorCode.INVALID_REFRESH_TOKEN, "No active session");
        }
        return withSession(authService.refresh(refreshToken, clientInfo(http)));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
                                HttpServletRequest http) {
        String authorization = http.getHeader(HttpHeaders.AUTHORIZATION);
        String accessToken = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : null;
        authService.logout(refreshToken, accessToken, clientInfo(http));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString())
                .build();
    }

    @GetMapping("/me")
    AuthenticatedUser me(@AuthenticationPrincipal AuthenticatedUser user) {
        return authService.currentUser(user.id());
    }

    private ResponseEntity<SessionResponse> withSession(AuthService.Session session) {
        long expiresIn = Duration.between(Instant.now(), session.accessTokenExpiresAt()).toSeconds();
        var body = new SessionResponse(session.accessToken(), "Bearer", Math.max(expiresIn, 0),
                session.accessTokenExpiresAt(), session.user());
        var cookie = cookie(session.refreshToken(), Duration.between(Instant.now(), session.refreshTokenExpiresAt()));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(body);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(properties.refreshToken().cookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    private static AuthService.ClientInfo clientInfo(HttpServletRequest http) {
        // X-Forwarded-For is honoured only through server.forward-headers-strategy behind a trusted proxy.
        return new AuthService.ClientInfo(http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT));
    }
}
