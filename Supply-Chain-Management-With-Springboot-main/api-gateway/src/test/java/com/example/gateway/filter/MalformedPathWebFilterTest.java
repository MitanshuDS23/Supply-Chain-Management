package com.example.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.WebFilterChain;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class MalformedPathWebFilterTest {

    /** Requests reach the filter as absolute URIs (scheme and host from the request, raw request-target path). */
    private static final String BASE = "http://localhost:8080";

    private final AtomicInteger passed = new AtomicInteger();
    private final WebFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return exchange.getResponse().setComplete();
    };
    private final MalformedPathWebFilter filter = new MalformedPathWebFilter(cors());

    private static UrlBasedCorsConfigurationSource cors() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of("http://localhost:3000"));
        config.setAllowedMethods(List.of("GET", "POST"));
        config.setAllowCredentials(true);
        config.setExposedHeaders(List.of("X-Request-Id"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    private MockServerWebExchange run(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, chain).block();
        return exchange;
    }

    private static URI uri(String rawPath) {
        return URI.create(BASE + rawPath);
    }

    private MockServerWebExchange get(String rawPath) {
        return run(MockServerHttpRequest.method(HttpMethod.GET, uri(rawPath)).build());
    }

    @Test
    void nonNormalisedPathsAre400Json() throws Exception {
        MockServerWebExchange ex = get("/api/products//29");

        assertThat(passed.get()).isZero();
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ex.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        JsonNode body = new ObjectMapper().readTree(ex.getResponse().getBodyAsString().block());
        assertThat(body.fieldNames()).toIterable().containsExactly("timestamp", "status", "error", "message", "path");
        assertThat(body.get("status").asInt()).isEqualTo(400);
        assertThat(body.get("error").asText()).isEqualTo("Bad Request");
        assertThat(body.get("message").asText()).isEqualTo("Malformed request URL");
        assertThat(body.get("path").asText()).isEqualTo("/api/products//29");
    }

    @Test
    void rejectsWhatTheServicesFirewallRejects() {
        List<String> malformed = List.of("//api/products", "/api//products/1", "/api/products///29", "/api/auth//me",
                "/api/orders//my", "/api/products/./29", "/api/products/../users", "/api/products/.", "/api/products/..",
                "/api/products/1%2F2", "/api/products/1%2f2", "/api/products/1%5C2", "/api/products/1%5c2",
                "/api/products/%2E%2E/x", "/api/products/%2e", "/api/products/1;jsessionid=x", "/api/auth/login;x=1",
                "/api/products/1%3B", "/api/products/1%25", "/api/products/1%00", "/api/products/1%0A", "/api/products/1%0d",
                "/api/products/caf\u00e9");
        for (String path : malformed) {
            assertThat(MalformedPathWebFilter.isMalformed(path)).as(path).isTrue();
            assertThat(get(path).getResponse().getStatusCode()).as(path).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(passed.get()).isZero();
        // Not representable as a java.net.URI, but checked all the same.
        assertThat(MalformedPathWebFilter.isMalformed("/api/products/1\u2028")).isTrue();
        assertThat(MalformedPathWebFilter.isMalformed("/api/products/1 2")).isTrue();
        assertThat(MalformedPathWebFilter.isMalformed("/api/products/1\\2")).isTrue();
    }

    @Test
    void normalPathsPass() {
        List<String> fine = List.of("/", "/api/products/29", "/api/products/29/", "/api/products/.well-known",
                "/api/products/v1.2", "/api/products/x..y", "/api/products/category/Home%20%26%20Garden",
                "/api/products/search?name=a%2Fb;c", "/actuator/health/liveness", "/api/auth/login");
        for (String path : fine) {
            assertThat(get(path).getResponse().getStatusCode()).as(path).isNotEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(passed.get()).isEqualTo(fine.size());
    }

    @Test
    void allowedOriginCanReadThe400() {
        MockServerWebExchange ex = run(MockServerHttpRequest.method(HttpMethod.GET, uri("/api/products//1"))
                .header(HttpHeaders.ORIGIN, "http://localhost:3000").build());

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        HttpHeaders headers = ex.getResponse().getHeaders();
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).containsExactly("http://localhost:3000");
        assertThat(headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");

        MockServerWebExchange foreign = run(MockServerHttpRequest.method(HttpMethod.GET, uri("/api/products//1"))
                .header(HttpHeaders.ORIGIN, "http://evil.example").build());
        assertThat(foreign.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(foreign.getResponse().getHeaders().containsKey(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isFalse();
    }

    @Test
    void preflightIsLeftToTheGatewayCorsHandling() {
        run(MockServerHttpRequest.method(HttpMethod.OPTIONS, uri("/api/products//1"))
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET").build());
        assertThat(passed.get()).isEqualTo(1);
    }

    @Test
    void worksWithoutCorsConfiguration() {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.GET, uri("/api/products/1%2F2"))
                .header(HttpHeaders.ORIGIN, "http://localhost:3000").build());
        new MalformedPathWebFilter().filter(ex, chain).block();
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void runsRightAfterTheCorrelationIdFilter() {
        assertThat(filter.getOrder()).isEqualTo(new CorrelationIdWebFilter().getOrder() + 1);
        assertThat(filter.getOrder()).isLessThan(AuthRateLimitGlobalFilter.ORDER);
    }
}
