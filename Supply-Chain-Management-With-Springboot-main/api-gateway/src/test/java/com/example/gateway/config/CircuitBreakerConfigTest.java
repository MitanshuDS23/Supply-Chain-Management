package com.example.gateway.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.client.circuitbreaker.ReactiveCircuitBreaker;
import org.springframework.cloud.gateway.support.NotFoundException;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class CircuitBreakerConfigTest {

    private ReactiveResilience4JCircuitBreakerFactory factory(Duration timeout) {
        GatewayProperties props = new GatewayProperties();
        props.getCircuitBreaker().setTimeout(timeout);
        ReactiveResilience4JCircuitBreakerFactory factory = new ReactiveResilience4JCircuitBreakerFactory(
                CircuitBreakerRegistry.ofDefaults(), TimeLimiterRegistry.ofDefaults());
        new GatewayConfig().defaultCircuitBreakerCustomizer(props).customize(factory);
        return factory;
    }

    @Test
    void defaultTimeLimiterDoesNotCutSlowButHealthyCalls() {
        // Resilience4J's own default would time out after 1s.
        ReactiveCircuitBreaker cb = factory(Duration.ofSeconds(35)).create("product-service");

        String result = cb.run(Mono.delay(Duration.ofMillis(1500)).thenReturn("ok"),
                t -> Mono.just("fallback")).block();

        assertThat(result).isEqualTo("ok");
    }

    @Test
    void callsLongerThanTheConfiguredTimeoutFallBack() {
        ReactiveCircuitBreaker cb = factory(Duration.ofMillis(100)).create("slow");

        String result = cb.run(Mono.delay(Duration.ofSeconds(2)).thenReturn("ok"),
                t -> Mono.just(t instanceof TimeoutException ? "timeout" : "other")).block();

        assertThat(result).isEqualTo("timeout");
    }

    @Test
    void missingInstanceFallsBackButDoesNotOpenTheBreaker() {
        ReactiveResilience4JCircuitBreakerFactory factory = factory(Duration.ofSeconds(35));
        ReactiveCircuitBreaker cb = factory.create("user-auth");
        for (int i = 0; i < 30; i++) {
            String r = cb.run(Mono.error(NotFoundException.create(true, "Unable to find instance for user-service")),
                    t -> Mono.just("fallback")).block();
            assertThat(r).isEqualTo("fallback");
        }
        assertThat(factory.getCircuitBreakerRegistry().circuitBreaker("user-auth").getState())
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void connectionFailuresOpenTheBreaker() {
        ReactiveResilience4JCircuitBreakerFactory factory = factory(Duration.ofSeconds(35));
        ReactiveCircuitBreaker cb = factory.create("order-service");
        for (int i = 0; i < 10; i++) {
            cb.run(Mono.error(new java.net.ConnectException("Connection refused")), t -> Mono.just("fallback")).block();
        }
        assertThat(factory.getCircuitBreakerRegistry().circuitBreaker("order-service").getState())
                .isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void defaultsMatchTheBrief() {
        GatewayProperties.CircuitBreaker cfg = new GatewayProperties().getCircuitBreaker();
        assertThat(cfg.getTimeout()).isGreaterThanOrEqualTo(Duration.ofSeconds(30));
    }
}
