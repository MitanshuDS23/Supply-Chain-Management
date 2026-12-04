package com.example.gateway.config;

import com.example.common.security.JwtProperties;
import com.example.common.security.JwtService;
import com.example.gateway.filter.AuthRateLimitGlobalFilter;
import com.example.gateway.filter.ClientIpResolver;
import com.example.gateway.filter.CorrelationIdWebFilter;
import com.example.gateway.filter.CorsResponseHeaderDedupeGlobalFilter;
import com.example.gateway.filter.JwtAuthenticationGlobalFilter;
import com.example.gateway.filter.MalformedPathWebFilter;
import com.example.gateway.filter.TokenBucketRateLimiter;
import com.example.gateway.web.JsonErrorWebExceptionHandler;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.reactive.error.ErrorAttributes;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.time.Duration;

/**
 * Creates the gateway's filters and helpers. Order for a request: CorrelationIdWebFilter, MalformedPathWebFilter,
 * route lookup and CORS check (pre-flights are answered there), then, only for a routed request,
 * CorsResponseHeaderDedupeGlobalFilter, AuthRateLimitGlobalFilter, JwtAuthenticationGlobalFilter, the filters from
 * application.yml and the service. JwtService (scm-common) is made here by hand: the gateway has no Spring Security.
 */
@Configuration
// ServerProperties and WebProperties: needed by the JSON error handler bean below.
@EnableConfigurationProperties({ JwtProperties.class, GatewayProperties.class, ServerProperties.class,
        WebProperties.class })
@Slf4j
public class GatewayConfig {

    @Bean
    public JwtService jwtService(JwtProperties jwtProperties) {
        return new JwtService(jwtProperties);
    }

    /**
     * Makes the gateway's own errors JSON. Because this bean exists, Spring Boot skips its own handler (order -1);
     * order -2 also puts this one before WebFlux's status handler (order 0).
     */
    @Bean
    @Order(-2)
    public ErrorWebExceptionHandler jsonErrorWebExceptionHandler(ErrorAttributes errorAttributes,
            WebProperties webProperties, ServerProperties serverProperties, ApplicationContext applicationContext,
            ServerCodecConfigurer codecs) {
        JsonErrorWebExceptionHandler handler = new JsonErrorWebExceptionHandler(errorAttributes,
                webProperties.getResources(), serverProperties.getError(), applicationContext);
        handler.setMessageWriters(codecs.getWriters());
        handler.setMessageReaders(codecs.getReaders());
        return handler;
    }

    @Bean
    public JwtAuthenticationGlobalFilter jwtAuthenticationGlobalFilter(JwtService jwtService,
            GatewayProperties properties) {
        return new JwtAuthenticationGlobalFilter(jwtService, properties.getSecurity().isRejectServiceTokens());
    }

    /** The deprecated trust-forwarded-for=true adds the private and loopback networks to the trusted proxies. */
    @Bean
    public ClientIpResolver clientIpResolver(GatewayProperties properties) {
        GatewayProperties.RateLimit rateLimit = properties.getRateLimit();
        if (rateLimit.isTrustForwardedFor()) {
            log.warn("gateway.rate-limit.trust-forwarded-for (AUTH_RATE_LIMIT_TRUST_XFF) is deprecated: forwarded "
                    + "client IPs are now accepted from any peer in {}. Set gateway.rate-limit.trusted-proxies "
                    + "(AUTH_RATE_LIMIT_TRUSTED_PROXIES) to the reverse proxy's address instead.",
                    ClientIpResolver.PRIVATE_NETWORKS);
        }
        ClientIpResolver resolver = ClientIpResolver.of(rateLimit.getTrustedProxies(),
                rateLimit.isTrustForwardedFor());
        if (resolver.hasTrustedProxies()) {
            log.info("Client IP: X-Real-IP / right-most X-Forwarded-For when the peer is a trusted proxy {}",
                    resolver.trustedProxies());
        } else {
            log.info("Client IP: TCP peer address (no trusted proxies; X-Real-IP / X-Forwarded-For are ignored)");
        }
        return resolver;
    }

    @Bean
    public AuthRateLimitGlobalFilter authRateLimitGlobalFilter(GatewayProperties properties,
            ClientIpResolver clientIpResolver) {
        GatewayProperties.RateLimit rateLimit = properties.getRateLimit();
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(rateLimit.getRequestsPerMinute(),
                Duration.ofMinutes(1), rateLimit.getMaxTrackedClients(), System::nanoTime);
        return new AuthRateLimitGlobalFilter(limiter, rateLimit.isEnabled(), rateLimit.getPaths(), clientIpResolver);
    }

    @Bean
    public CorrelationIdWebFilter correlationIdWebFilter(ClientIpResolver clientIpResolver) {
        return new CorrelationIdWebFilter(clientIpResolver);
    }

    @Bean
    public MalformedPathWebFilter malformedPathWebFilter(GlobalCorsProperties globalCorsProperties) {
        UrlBasedCorsConfigurationSource cors = new UrlBasedCorsConfigurationSource();
        cors.setCorsConfigurations(globalCorsProperties.getCorsConfigurations());
        return new MalformedPathWebFilter(cors);
    }

    @Bean
    public CorsResponseHeaderDedupeGlobalFilter corsResponseHeaderDedupeGlobalFilter() {
        return new CorsResponseHeaderDedupeGlobalFilter();
    }

    /**
     * Circuit breaker and timeout of every route. The timeout is longer than the HTTP client's (30 s), so slow but
     * healthy calls finish. NotFoundException (no instance registered yet) gets the 503 fallback but is not counted
     * as a failure, so a service that is still starting does not leave the breaker open.
     */
    @Bean
    public Customizer<ReactiveResilience4JCircuitBreakerFactory> defaultCircuitBreakerCustomizer(
            GatewayProperties properties) {
        GatewayProperties.CircuitBreaker settings = properties.getCircuitBreaker();
        // Spring calls the outer lambda once; the factory calls the inner one once per breaker name
        // (the "name" of a CircuitBreaker filter in application.yml).
        return factory -> factory.configureDefault(breakerName -> new Resilience4JConfigBuilder(breakerName)
                .timeLimiterConfig(timeLimiterConfig(settings))
                .circuitBreakerConfig(circuitBreakerConfig(settings))
                .build());
    }

    /** How long a call to a service may take. */
    private static TimeLimiterConfig timeLimiterConfig(GatewayProperties.CircuitBreaker settings) {
        return TimeLimiterConfig.custom()
                .timeoutDuration(settings.getTimeout())
                .cancelRunningFuture(true)
                .build();
    }

    private static CircuitBreakerConfig circuitBreakerConfig(GatewayProperties.CircuitBreaker settings) {
        return CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.getSlidingWindowSize())
                .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
                .failureRateThreshold(settings.getFailureRateThreshold())
                .waitDurationInOpenState(settings.getWaitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(3)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .ignoreExceptions(NotFoundException.class)
                .build();
    }
}
