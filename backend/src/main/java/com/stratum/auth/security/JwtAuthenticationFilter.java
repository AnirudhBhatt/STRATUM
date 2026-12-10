package com.stratum.auth.security;

import java.io.IOException;
import java.util.stream.Stream;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates requests that carry a Bearer token. An invalid token leaves the request anonymous, and the
 * entry point then answers 401; the filter itself never writes responses.
 */
class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final TokenDenyList denyList;

    JwtAuthenticationFilter(JwtService jwtService, TokenDenyList denyList) {
        this.jwtService = jwtService;
        this.denyList = denyList;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(PREFIX)) {
            jwtService.verifyToken(header.substring(PREFIX.length()).trim())
                    .filter(token -> !denyList.isRevoked(token.tokenId(), token.user().id(), token.issuedAt()))
                    .map(JwtService.VerifiedToken::user)
                    .ifPresent(user -> {
                var authorities = Stream.concat(
                                user.permissions().stream(),
                                user.roles().stream().map(r -> "ROLE_" + r))
                        .map(SimpleGrantedAuthority::new)
                        .toList();
                var authentication = new UsernamePasswordAuthenticationToken(user, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
                MDC.put("userId", user.id().toString());
            });
        }
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("userId");
        }
    }
}
