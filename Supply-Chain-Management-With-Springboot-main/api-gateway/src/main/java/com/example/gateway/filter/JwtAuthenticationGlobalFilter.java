package com.example.gateway.filter;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtService;
import com.example.common.security.Roles;
import com.example.gateway.web.ErrorResponses;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.util.Set;

/**
 * Checks the login token before a request goes to a service. Open to everyone: POST /api/auth/login and
 * /api/auth/signup, every OPTIONS request and /actuator/health/**; the rest needs a valid Bearer token, else a JSON
 * 401. X-User-Name / X-User-Roles from the client are always removed, and set again from the token for a logged-in
 * user. Authorization is passed on unchanged: every service checks the token again.
 */
@Slf4j
@RequiredArgsConstructor
public class JwtAuthenticationGlobalFilter implements GlobalFilter, Ordered {

    public static final String USER_HEADER = "X-User-Name";
    public static final String ROLES_HEADER = "X-User-Roles";
    /** Attribute key of the checked AuthUser (read by the access log). */
    public static final String AUTH_USER_ATTR = JwtAuthenticationGlobalFilter.class.getName() + ".user";
    /** After the auth rate limiter, before the route's own filters. */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    static final String MISSING_TOKEN = "Authentication required: send 'Authorization: Bearer <token>'";
    static final String INVALID_TOKEN = "Invalid or expired token";
    private static final String BEARER = "Bearer ";

    private static final Set<String> PUBLIC_POST_PATHS = Set.of("/api/auth/login", "/api/auth/signup");
    private static final PathPattern HEALTH = PathPatternParser.defaultInstance.parse("/actuator/health/**");

    private final JwtService jwtService;
    private final boolean rejectServiceTokens;

    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * How to read a filter: "return chain.filter(exchange)" passes the request on (next filter, then the
     * service), "return ErrorResponses.write(...)" answers here. The gateway is non-blocking (WebFlux), so both
     * hand back the rest of the work as a Mono, and Spring runs it.
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (isPublic(request)) {
            return chain.filter(withIdentity(exchange, null));
        }

        String token = bearerToken(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (token == null) {
            return unauthorized(exchange, MISSING_TOKEN);
        }
        AuthUser user;
        try {
            user = jwtService.parse(token);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Rejected JWT on {} {}: {}", request.getMethod(), request.getPath(), e.getMessage());
            return unauthorized(exchange, INVALID_TOKEN);
        }
        if (user.username() == null || user.username().isBlank()) {
            return unauthorized(exchange, INVALID_TOKEN);
        }
        if (rejectServiceTokens && user.hasRole(Roles.SERVICE)) {
            log.warn("Rejected SERVICE token for '{}' at the gateway on {} {}", user.username(), request.getMethod(),
                    request.getPath());
            return ErrorResponses.write(exchange, HttpStatus.FORBIDDEN,
                    "Service tokens are not accepted from external clients");
        }
        exchange.getAttributes().put(AUTH_USER_ATTR, user);
        return chain.filter(withIdentity(exchange, user));
    }

    static boolean isPublic(ServerHttpRequest request) {
        HttpMethod method = request.getMethod();
        if (HttpMethod.OPTIONS.equals(method)) {
            return true;
        }
        String path = request.getPath().pathWithinApplication().value();
        if (HEALTH.matches(request.getPath().pathWithinApplication())) {
            return true;
        }
        return HttpMethod.POST.equals(method) && PUBLIC_POST_PATHS.contains(path);
    }

    /** "Bearer" in any case; null when there is no token. */
    static String bearerToken(String header) {
        if (header == null || header.length() <= BEARER.length()) {
            return null;
        }
        String prefix = header.substring(0, BEARER.length());
        if (!prefix.equalsIgnoreCase(BEARER)) {
            return null;
        }
        String token = header.substring(BEARER.length()).trim();
        if (token.isEmpty()) {
            return null;
        }
        return token;
    }

    /** Removes the identity headers the client sent and, for a logged-in user, sets them from the token. */
    private static ServerWebExchange withIdentity(ServerWebExchange exchange, AuthUser user) {
        HttpHeaders incoming = exchange.getRequest().getHeaders();
        boolean clientSentIdentityHeaders = incoming.containsKey(USER_HEADER) || incoming.containsKey(ROLES_HEADER);
        if (user == null && !clientSentIdentityHeaders) {
            return exchange;
        }
        // Request headers are read-only: mutate() builds a changed copy of the request.
        ServerHttpRequest newRequest = exchange.getRequest().mutate().headers(headers -> {
            headers.remove(USER_HEADER);
            headers.remove(ROLES_HEADER);
            if (user != null) {
                headers.set(USER_HEADER, user.username());
                headers.set(ROLES_HEADER, String.join(",", user.roles()));
            }
        }).build();
        return exchange.mutate().request(newRequest).build();
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return ErrorResponses.write(exchange, HttpStatus.UNAUTHORIZED, message);
    }
}
