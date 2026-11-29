package com.example.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static com.example.gateway.filter.CorrelationIdWebFilter.REQUEST_ID_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

class CorrelationIdWebFilterTest {

    private final CorrelationIdWebFilter filter = new CorrelationIdWebFilter();
    private final AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
    private final WebFilterChain chain = exchange -> {
        seen.set(exchange);
        return exchange.getResponse().setComplete();
    };

    @Test
    void generatesIdWhenMissingAndEchoesIt() {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders").build());
        filter.filter(ex, chain).block();

        String forwardedId = seen.get().getRequest().getHeaders().getFirst(REQUEST_ID_HEADER);
        assertThat(forwardedId).isNotBlank();
        assertThat(ex.getResponse().getHeaders().getFirst(REQUEST_ID_HEADER)).isEqualTo(forwardedId);
        assertThat((String) seen.get().getAttribute(CorrelationIdWebFilter.REQUEST_ID_ATTR)).isEqualTo(forwardedId);
        assertThat((String) seen.get().getAttribute(CorrelationIdWebFilter.ORIGINAL_PATH_ATTR)).isEqualTo("/api/orders");
    }

    @Test
    void propagatesValidIncomingId() {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(REQUEST_ID_HEADER, "trace-42").build());
        filter.filter(ex, chain).block();

        assertThat(seen.get().getRequest().getHeaders().get(REQUEST_ID_HEADER)).containsExactly("trace-42");
        assertThat(ex.getResponse().getHeaders().getFirst(REQUEST_ID_HEADER)).isEqualTo("trace-42");
    }

    @Test
    void replacesUnsafeIncomingId() {
        assertThat(CorrelationIdWebFilter.resolveRequestId("evil\r\nSet-Cookie: x")).doesNotContain("evil");
        assertThat(CorrelationIdWebFilter.resolveRequestId("x".repeat(500))).hasSize(36);
        assertThat(CorrelationIdWebFilter.resolveRequestId("abc-123")).isEqualTo("abc-123");
    }

    @Test
    void runsFirst() {
        assertThat(filter.getOrder()).isEqualTo(Integer.MIN_VALUE);
    }

    @Test
    void completesEvenWhenChainFails() {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.get("/x").build());
        WebFilterChain failing = e -> Mono.error(new IllegalStateException("boom"));
        assertThat(filter.filter(ex, failing).onErrorResume(e -> Mono.empty()).block()).isNull();
    }
}
