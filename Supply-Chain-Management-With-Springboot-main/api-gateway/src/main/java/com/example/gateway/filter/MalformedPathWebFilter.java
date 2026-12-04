package com.example.gateway.filter;

import com.example.gateway.web.ErrorResponses;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.lang.Nullable;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.CorsProcessor;
import org.springframework.web.cors.reactive.CorsUtils;
import org.springframework.web.cors.reactive.DefaultCorsProcessor;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Locale;

/**
 * Refuses suspicious paths with a JSON 400 "Malformed request URL" before routing. Refused (path only, never
 * the query string): "//", "." and ".." parts, ";", backslashes, the codes in FORBIDDEN_ENCODED, spaces and anything
 * else that is not printable ASCII. The services refuse the same URLs (Spring Security's firewall), so the answer is
 * the same as on a service's own port. Runs right after CorrelationIdWebFilter, so the 400 has an X-Request-Id and
 * is logged. Pre-flights are let through; for an allowed origin the 400 gets CORS headers, so a browser can read it.
 */
@Slf4j
public class MalformedPathWebFilter implements WebFilter, Ordered {

    public static final int ORDER = CorrelationIdWebFilter.ORDER + 1;
    public static final String MESSAGE = "Malformed request URL";

    /** The encoded forms of / \ . % ; NUL CR LF. Lower-case; the raw path is compared case-insensitively. */
    private static final List<String> FORBIDDEN_ENCODED = List.of("%2f", "%5c", "%2e", "%25", "%3b", "%00", "%0d", "%0a");

    @Nullable
    private final CorsConfigurationSource corsConfigurationSource;
    private final CorsProcessor corsProcessor = new DefaultCorsProcessor();

    public MalformedPathWebFilter() {
        this(null);
    }

    public MalformedPathWebFilter(@Nullable CorsConfigurationSource corsConfigurationSource) {
        this.corsConfigurationSource = corsConfigurationSource;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        boolean reject = isMalformed(request.getURI().getRawPath()) && !CorsUtils.isPreFlightRequest(request);
        if (!reject) {
            return chain.filter(exchange);
        }
        log.debug("Rejected malformed URL {} {}", request.getMethod(), request.getPath());
        addCorsHeaders(exchange);
        return ErrorResponses.write(exchange, HttpStatus.BAD_REQUEST, MESSAGE);
    }

    /** Access-Control-Allow-Origin etc. are added only for an allowed origin. */
    private void addCorsHeaders(ServerWebExchange exchange) {
        if (corsConfigurationSource == null) {
            return;
        }
        CorsConfiguration config = corsConfigurationSource.getCorsConfiguration(exchange);
        if (config != null) {
            corsProcessor.process(config, exchange);
        }
    }

    /** @param rawPath the path exactly as the client sent it (still percent-encoded) */
    static boolean isMalformed(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return false;
        }
        if (rawPath.contains("//") || rawPath.contains(";") || rawPath.contains("\\")) {
            return true;
        }
        if (hasNonPrintableCharacter(rawPath) || hasForbiddenEncodedCharacter(rawPath)) {
            return true;
        }
        return hasDotSegment(rawPath);
    }

    /** True when a character is not printable ASCII (a space, a control character or anything above '~'). */
    private static boolean hasNonPrintableCharacter(String path) {
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c <= ' ' || c > '~') {
                return true;
            }
        }
        return false;
    }

    private static boolean hasForbiddenEncodedCharacter(String path) {
        if (!path.contains("%")) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String encoded : FORBIDDEN_ENCODED) {
            if (lower.contains(encoded)) {
                return true;
            }
        }
        return false;
    }

    /** True for a "." or ".." part anywhere: "/./", "/../", a trailing "/." or "/..". */
    private static boolean hasDotSegment(String path) {
        for (String segment : path.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
        }
        return false;
    }
}
