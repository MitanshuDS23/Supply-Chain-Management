package com.example.gateway.web;

import com.example.gateway.filter.CorrelationIdWebFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The JSON 503 when a service cannot be reached (down, not registered yet, connection refused or too slow).
 * The routes in application.yml forward such requests here (fallbackUri: forward:/fallback/service-name).
 */
@RestController
@Slf4j
public class FallbackController {

    /** For example order-service. */
    private static final Pattern SERVICE_NAME = Pattern.compile("^[a-z][a-z0-9-]{0,63}$");

    /** Any HTTP method on purpose: a failed request is forwarded here with its own method. */
    @RequestMapping("/fallback/{service}")
    public ResponseEntity<Map<String, Object>> fallback(@PathVariable String service, ServerWebExchange exchange) {
        Throwable cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
        String path = originalPath(exchange);
        if (cause == null) {
            // Not forwarded by a circuit breaker: a client called /fallback/** directly.
            String message = ErrorResponses.noRouteMessage(exchange.getRequest().getMethod(), path);
            return jsonResponse(HttpStatus.NOT_FOUND, message, path);
        }
        // {service} is client input, so it is used only if it looks like a service name.
        String name = "Service";
        if (SERVICE_NAME.matcher(service).matches()) {
            name = service;
        }
        log.warn("Fallback for {} on {}: {}: {}", name, path, cause.getClass().getSimpleName(), cause.getMessage());
        return jsonResponse(HttpStatus.SERVICE_UNAVAILABLE, name + " is temporarily unavailable", path);
    }

    private static ResponseEntity<Map<String, Object>> jsonResponse(HttpStatus status, String message, String path) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ErrorResponses.body(status, message, path));
    }

    /** The path the client asked for (the request now points to /fallback/...). */
    private static String originalPath(ServerWebExchange exchange) {
        String original = exchange.getAttribute(CorrelationIdWebFilter.ORIGINAL_PATH_ATTR);
        if (original != null) {
            return original;
        }
        Set<URI> urls = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ORIGINAL_REQUEST_URL_ATTR);
        if (urls != null && !urls.isEmpty()) {
            return urls.iterator().next().getRawPath();
        }
        return exchange.getRequest().getPath().value();
    }
}
