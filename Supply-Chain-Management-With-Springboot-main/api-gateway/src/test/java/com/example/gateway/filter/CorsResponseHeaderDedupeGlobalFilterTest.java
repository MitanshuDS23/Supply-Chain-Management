package com.example.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CorsResponseHeaderDedupeGlobalFilterTest {

    private final CorsResponseHeaderDedupeGlobalFilter filter = new CorsResponseHeaderDedupeGlobalFilter();

    @Test
    void duplicatesAreRemovedBeforeCommit() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/products/1"));
        // What the gateway's CORS handling writes, followed by what a proxied service response appends.
        GatewayFilterChain proxied = ex -> {
            HttpHeaders h = ex.getResponse().getHeaders();
            h.add(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000");
            h.add(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
            h.addAll(HttpHeaders.VARY, List.of("Origin", "Access-Control-Request-Method", "Access-Control-Request-Headers"));
            h.addAll(HttpHeaders.VARY, List.of("Origin", "access-control-request-method", "Access-Control-Request-Headers, Accept-Encoding"));
            h.add(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
            h.add(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
            return ex.getResponse().setComplete();
        };

        filter.filter(exchange, proxied).block();

        HttpHeaders headers = exchange.getResponse().getHeaders();
        assertThat(exchange.getResponse().isCommitted()).isTrue();
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).containsExactly("http://localhost:3000");
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).containsExactly("true");
        assertThat(headers.get(HttpHeaders.VARY)).containsExactly("Origin", "Access-Control-Request-Method",
                "Access-Control-Request-Headers", "Accept-Encoding");
    }

    @Test
    void alsoRunsForResponsesWrittenElsewhereAndLeavesSingleValuesAlone() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders/1"));
        // e.g. the circuit-breaker fallback: written by another handler, after this filter returned.
        GatewayFilterChain fallback = ex -> {
            ex.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
            ex.getResponse().getHeaders().add(HttpHeaders.VARY, "Origin, Accept-Encoding");
            return ex.getResponse().writeWith(reactor.core.publisher.Mono.just(
                    ex.getResponse().bufferFactory().wrap("{}".getBytes())));
        };

        filter.filter(exchange, fallback).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().get(HttpHeaders.VARY)).containsExactly("Origin, Accept-Encoding");
    }

    @Test
    void wildcardVaryWins() {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(HttpHeaders.VARY, List.of("Origin", "*", "Origin"));
        CorsResponseHeaderDedupeGlobalFilter.dedupe(headers);
        assertThat(headers.get(HttpHeaders.VARY)).containsExactly("*");
    }
}
