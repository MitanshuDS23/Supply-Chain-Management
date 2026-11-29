package com.example.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Makes sure a response carries each CORS header only once. The gateway adds the CORS headers first and the
 * headers of the service's answer are added after them, so a header such as {@code Vary} can appear twice.
 *
 * <p>It is used instead of Spring Cloud Gateway's {@code DedupeResponseHeader} filter, which failed on
 * circuit-breaker fallback responses because it ran after the response was already written. This filter does
 * its work in {@link ServerHttpResponse#beforeCommit}, while the headers can still be changed.
 */
public class CorsResponseHeaderDedupeGlobalFilter implements GlobalFilter, Ordered {

    /** Keep the first value (the gateway's own). */
    static final List<String> RETAIN_FIRST = List.of(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN,
            HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS);

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpResponse response = exchange.getResponse();
        response.beforeCommit(() -> {
            dedupe(response.getHeaders());
            return Mono.empty();
        });
        return chain.filter(exchange);
    }

    static void dedupe(HttpHeaders headers) {
        for (String name : RETAIN_FIRST) {
            List<String> values = headers.get(name);
            if (values != null && values.size() > 1) {
                headers.set(name, values.get(0));
            }
        }
        dedupeVary(headers);
    }

    /** "Vary" may list several header names, on several lines: keep every name once. */
    private static void dedupeVary(HttpHeaders headers) {
        List<String> varyLines = headers.get(HttpHeaders.VARY);
        if (varyLines == null || varyLines.size() <= 1) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (String line : varyLines) {
            for (String name : line.split(",")) {
                if (!name.isBlank()) {
                    names.add(name.trim());
                }
            }
        }
        List<String> uniqueNames = unique(names);
        if (uniqueNames.size() < names.size()) {
            headers.put(HttpHeaders.VARY, uniqueNames);
        }
    }

    /** The names in first-seen order, compared case-insensitively; just "*" if present. */
    private static List<String> unique(List<String> tokens) {
        if (tokens.contains("*")) {
            return List.of("*");
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String token : tokens) {
            unique.putIfAbsent(token.toLowerCase(Locale.ROOT), token);
        }
        return new ArrayList<>(unique.values());
    }
}
