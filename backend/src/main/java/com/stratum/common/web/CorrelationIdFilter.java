package com.stratum.common.web;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Accepts a caller-supplied {@code X-Correlation-Id} (UUID only, so arbitrary text never reaches logs)
 * or creates one, exposes it through the MDC for logs and audit records, and echoes it on the response.
 * Runs before Spring Security so 401 and 403 responses carry the id as well.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID correlationId = parse(request.getHeader(HEADER));
        MDC.put(MDC_KEY, correlationId.toString());
        response.setHeader(HEADER, correlationId.toString());
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    private static UUID parse(String header) {
        if (header != null) {
            try {
                return UUID.fromString(header.trim());
            } catch (IllegalArgumentException ignored) {
                // fall through: an invalid id is replaced, never propagated
            }
        }
        return UUID.randomUUID();
    }

    /** Correlation id of the current request thread, or a fresh one outside a request. */
    public static UUID current() {
        String value = MDC.get(MDC_KEY);
        return value != null ? UUID.fromString(value) : UUID.randomUUID();
    }
}
