package com.example.common.security;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Authentication middleware: reads "Authorization: Bearer &lt;jwt&gt;", validates it and puts an
 * {@link AuthUser} into the SecurityContext. Requests without a valid token stay anonymous and are
 * rejected by the filter chain with 401 unless the path is public.
 */
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String BEARER = "Bearer ";
    /** Request attribute set when a token was sent but rejected, so the 401 can say "invalid or expired". */
    public static final String JWT_ERROR_ATTRIBUTE = "jwt_error";

    private final JwtService jwtService;
    private final String serviceName;

    /** Without a service name SERVICE tokens are accepted whatever their audience (tests only). */
    public JwtAuthenticationFilter(JwtService jwtService) {
        this(jwtService, null);
    }

    /** @param serviceName this service's spring.application.name: SERVICE tokens must be addressed to it */
    public JwtAuthenticationFilter(JwtService jwtService, String serviceName) {
        this.jwtService = jwtService;
        this.serviceName = serviceName;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = bearerToken(request);
        boolean alreadyAuthenticated = SecurityContextHolder.getContext().getAuthentication() != null;
        if (token != null && !alreadyAuthenticated) {
            authenticate(token, request);
        }
        chain.doFilter(request, response);
    }

    /** The token of an "Authorization: Bearer &lt;token&gt;" header; null if the header is missing or has no token. */
    private static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        // the scheme is case-insensitive (RFC 7235), as at the gateway
        boolean isBearer = header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length());
        if (!isBearer) {
            return null;
        }
        String token = header.substring(BEARER.length());
        return token.isBlank() ? null : token.trim();
    }

    /** Validates the token and stores the caller in the SecurityContext; an invalid token leaves the request anonymous. */
    private void authenticate(String token, HttpServletRequest request) {
        try {
            AuthUser user = jwtService.parse(token, serviceName);
            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            for (String role : user.roles()) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
            }
            var authentication = new UsernamePasswordAuthenticationToken(user, token, authorities);
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Rejected JWT on {} {}: {}", request.getMethod(), request.getRequestURI(), e.getMessage());
            request.setAttribute(JWT_ERROR_ATTRIBUTE, e.getMessage());
        }
    }
}
