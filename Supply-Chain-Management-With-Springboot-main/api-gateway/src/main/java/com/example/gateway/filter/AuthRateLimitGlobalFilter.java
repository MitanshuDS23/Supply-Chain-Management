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
 * Protects login and signup against password guessing: each client IP may call them only a limited number
 * of times per minute (default 20). Extra requests get a JSON 429 with a {@code Retry-After} header.
 * The client IP comes from {@link ClientIpResolver}.
 */
@Slf4j
public class AuthRateLimitGlobalFilter implements GlobalFilter, Ordered {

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
        boolean isLimitedRequest = enabled && !HttpMethod.OPTIONS.equals(request.getMethod()) && paths.contains(path);
        if (!isLimitedRequest) {
            return chain.filter(exchange);
        }
        String client = clientIp(request);
        TokenBucketRateLimiter.Decision decision = limiter.tryAcquire(client + '|' + path);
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

    /**
     * The path the way the service will read it: decoded, without empty parts or a trailing slash.
     * So "/api/auth/%6Cogin" or "/api/auth//login/" cannot get around the limit.
     */
    static String normalizedPath(ServerHttpRequest request) {
        StringBuilder path = new StringBuilder();
        for (PathContainer.Element element : request.getPath().pathWithinApplication().elements()) {
            if (element instanceof PathContainer.PathSegment segment && !segment.valueToMatch().isEmpty()) {
                path.append('/').append(segment.valueToMatch());
            }
        }
        return path.length() == 0 ? "/" : path.toString();
    }

    String clientIp(ServerHttpRequest request) {
        return clientIpResolver.resolve(request);
    }
}
