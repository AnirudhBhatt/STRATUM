package com.stratum.auth.security;

import java.io.IOException;
import java.net.URI;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.auth.RateLimitProperties;
import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.GlobalExceptionHandler;

/**
 * Applies the documented limits to /api/** after authentication, so signed-in callers are limited per user:
 * login per client IP, other anonymous calls (refresh, logout) per IP as writes, and authenticated reads and writes
 * per user. Every limited response carries {@code RateLimit-Limit} and {@code RateLimit-Remaining}; a refusal is a
 * 429 problem with {@code Retry-After}.
 *
 * <p>The client IP is the connection's remote address. Behind a reverse proxy, set
 * {@code server.forward-headers-strategy=native} so the proxy's forwarded address is used.
 */
class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;
    private final RateLimitProperties limits;
    private final ObjectMapper json;

    RateLimitFilter(RateLimiter limiter, RateLimitProperties limits, ObjectMapper json) {
        this.limiter = limiter;
        this.limits = limits;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !limits.enabled() || !request.getRequestURI().startsWith("/api/")
                || HttpMethod.OPTIONS.matches(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean read = HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod());
        RateLimiter.Decision decision;
        if (HttpMethod.POST.matches(request.getMethod()) && "/api/v1/auth/login".equals(request.getRequestURI())) {
            decision = limiter.check("login", request.getRemoteAddr(), limits.loginPerMinute());
        } else if (SecurityContextHolder.getContext().getAuthentication() != null
                && SecurityContextHolder.getContext().getAuthentication().getPrincipal() instanceof AuthenticatedUser user) {
            decision = read ? limiter.check("read", user.id().toString(), limits.readsPerMinute())
                    : limiter.check("write", user.id().toString(), limits.writesPerMinute());
        } else {
            decision = limiter.check(read ? "anon-read" : "anon-write", request.getRemoteAddr(),
                    read ? limits.readsPerMinute() : limits.writesPerMinute());
        }
        response.setHeader("RateLimit-Limit", String.valueOf(decision.limit()));
        response.setHeader("RateLimit-Remaining", String.valueOf(decision.remaining()));
        if (!decision.allowed()) {
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
            var body = GlobalExceptionHandler.problem(ErrorCode.RATE_LIMITED.status(), ErrorCode.RATE_LIMITED.title(),
                    ErrorCode.RATE_LIMITED.name(), "Limit of " + decision.limit() + " requests per minute reached; retry in "
                            + decision.retryAfterSeconds() + " s", request);
            body.setType(URI.create(ErrorCode.RATE_LIMITED.typeUri()));
            response.setStatus(ErrorCode.RATE_LIMITED.status().value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            json.writeValue(response.getOutputStream(), body);
            return;
        }
        chain.doFilter(request, response);
    }
}
