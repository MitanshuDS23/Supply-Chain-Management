package com.example.gateway.filter;

import com.example.gateway.web.ErrorResponses;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;

/**
 * Protects login and signup against password guessing: a limited number of calls per minute and client IP
 * (default 20). Extra requests get a JSON 429 with a Retry-After header.
 */
@Slf4j
public class AuthRateLimitGlobalFilter implements GlobalFilter, Ordered {

    /** After the CORS header clean-up, before the JWT filter (+10). */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 5;

    private final TokenBucketRateLimiter limiter;
    private final boolean enabled;
    private final Set<String> paths;
    private final ClientIpResolver clientIpResolver;

    public AuthRateLimitGlobalFilter(TokenBucketRateLimiter limiter, boolean enabled, List<String> paths,
            ClientIpResolver clientIpResolver) {
        this.limiter = limiter;
        this.enabled = enabled;
        this.paths = Set.copyOf(paths);
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = normalizedPath(request);
        if (!isLimited(request, path)) {
            return chain.filter(exchange);
        }
        String client = clientIp(request);
        String bucketKey = client + '|' + path; // one bucket per client and path
        TokenBucketRateLimiter.Decision decision = limiter.tryAcquire(bucketKey);
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.set("X-RateLimit-Limit", String.valueOf(decision.limit()));
        headers.set("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
        if (decision.allowed()) {
            return chain.filter(exchange);
        }
        log.warn("Rate limit exceeded on {} for client {}", path, client);
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        return ErrorResponses.write(exchange, HttpStatus.TOO_MANY_REQUESTS,
                "Too many requests. Retry after " + decision.retryAfterSeconds() + " second(s)");
    }

    /** OPTIONS requests (CORS pre-flights) are never limited. */
    private boolean isLimited(ServerHttpRequest request, String path) {
        if (!enabled) {
            return false;
        }
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return false;
        }
        return paths.contains(path);
    }

    /**
     * The path decoded, without ";params", empty parts or a trailing slash, so that "/api/auth/%6Cogin" or
     * "/api/auth//login/" cannot get around the limit.
     */
    static String normalizedPath(ServerHttpRequest request) {
        StringBuilder path = new StringBuilder();
        // Elements are "/" separators and segments such as "api"; empty segments are skipped.
        for (PathContainer.Element element : request.getPath().pathWithinApplication().elements()) {
            if (element instanceof PathContainer.PathSegment) {
                PathContainer.PathSegment segment = (PathContainer.PathSegment) element;
                String value = segment.valueToMatch();
                if (!value.isEmpty()) {
                    path.append('/').append(value);
                }
            }
        }
        if (path.length() == 0) {
            return "/";
        }
        return path.toString();
    }

    String clientIp(ServerHttpRequest request) {
        return clientIpResolver.resolve(request);
    }
}
