package com.example.common.security;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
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
 * Reads the "Authorization: Bearer token" header, checks the token and puts the caller (an AuthUser) into the
 * SecurityContext. A request without a valid token stays anonymous; the security filter chain then answers
 * 401 unless the path is public.
 */
@Slf4j
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String BEARER = "Bearer ";
    /** Request attribute set when a token was sent but rejected, so the 401 can say "invalid or expired". */
    public static final String JWT_ERROR_ATTRIBUTE = "jwt_error";

    private final JwtService jwtService;
    /** This service's spring.application.name; a SERVICE token must be addressed to it (not checked when null). */
    private final String serviceName;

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

    /** The token of an "Authorization: Bearer token" header; null if there is no such header or no token in it. */
    private static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() < BEARER.length()) {
            return null;
        }
        // the word "Bearer" may be written in any case (RFC 7235), as at the gateway
        String scheme = header.substring(0, BEARER.length());
        if (!scheme.equalsIgnoreCase(BEARER)) {
            return null;
        }
        String token = header.substring(BEARER.length());
        if (token.isBlank()) {
            return null;
        }
        return token.trim();
    }

    private void authenticate(String token, HttpServletRequest request) {
        try {
            AuthUser user = jwtService.parse(token, serviceName);
            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            for (String role : user.roles()) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
            }
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(user, token, authorities);
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Rejected JWT on {} {}: {}", request.getMethod(), request.getRequestURI(), e.getMessage());
            request.setAttribute(JWT_ERROR_ATTRIBUTE, e.getMessage());
        }
    }
}
