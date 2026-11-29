package com.example.gateway.web;

import com.example.gateway.filter.CorrelationIdWebFilter;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FallbackControllerTest {

    private final FallbackController controller = new FallbackController();

    private static MockServerWebExchange forwardedByCircuitBreaker(String path) {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.get(path));
        ex.getAttributes().put(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR,
                new IllegalStateException("Connection refused"));
        ex.getAttributes().put(CorrelationIdWebFilter.ORIGINAL_PATH_ATTR, "/api/orders/7");
        return ex;
    }

    @Test
    void returns503WithServiceName() {
        MockServerWebExchange ex = forwardedByCircuitBreaker("/fallback/order-service");

        ResponseEntity<Map<String, Object>> res = controller.fallback("order-service", ex);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(res.getBody()).containsEntry("status", 503)
                .containsEntry("error", "Service Unavailable")
                .containsEntry("message", "order-service is temporarily unavailable")
                .containsEntry("path", "/api/orders/7");
    }

    @Test
    void directCallsWithoutCircuitBreakerAre404() {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.get("/fallback/order-service"));

        assertThat(controller.fallback("order-service", ex).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void doesNotReflectArbitraryInput() {
        MockServerWebExchange ex = forwardedByCircuitBreaker("/fallback/x");

        assertThat(controller.fallback("<script>", ex).getBody())
                .containsEntry("message", "Service is temporarily unavailable");
    }
}
