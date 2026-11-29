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
 * The answer when a service cannot be reached (it is down, not registered yet, refused the connection or
 * took too long). The routes in application.yml send such requests here
 * ({@code fallbackUri: forward:/fallback/<service>}) and the client gets a JSON 503.
 */
@RestController
@Slf4j
public class FallbackController {

    private static final Pattern SERVICE_NAME = Pattern.compile("^[a-z][a-z0-9-]{0,63}$");

    @RequestMapping("/fallback/{service}")
    public ResponseEntity<Map<String, Object>> fallback(@PathVariable String service, ServerWebExchange exchange) {
        Throwable cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
        String path = originalPath(exchange);
        if (cause == null) {
            // Not forwarded by a circuit breaker: a client called /fallback/** directly.
            String message = "No route found for " + exchange.getRequest().getMethod() + " " + path;
            return jsonResponse(HttpStatus.NOT_FOUND, message, path);
        }
        String name = SERVICE_NAME.matcher(service).matches() ? service : "Service";
        log.warn("Fallback for {} on {}: {}: {}", name, path, cause.getClass().getSimpleName(), cause.getMessage());
        return jsonResponse(HttpStatus.SERVICE_UNAVAILABLE, name + " is temporarily unavailable", path);
    }

    private static ResponseEntity<Map<String, Object>> jsonResponse(HttpStatus status, String message, String path) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ErrorResponses.body(status, message, path));
    }

    /** The path the client asked for (the request has been forwarded to /fallback/... by now). */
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
