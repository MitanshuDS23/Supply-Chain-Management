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
 * Creates the gateway's filters and helpers. {@link JwtService} comes from scm-common but is created here by
 * hand, because the gateway does not use Spring Security (scm-common's security setup is for the services).
 */
@Configuration
@EnableConfigurationProperties({ JwtProperties.class, GatewayProperties.class, ServerProperties.class,
        WebProperties.class })
@Slf4j
public class GatewayConfig {

    @Bean
    public JwtService jwtService(JwtProperties jwtProperties) {
        return new JwtService(jwtProperties);
    }

    /**
     * Makes the gateway's own error responses JSON. It has the same order as Spring Boot's error handler,
     * which is not created because this bean exists.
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

    /**
     * Finds the real client IP (for rate limiting and the access log). The X-Real-IP / X-Forwarded-For headers
     * are believed only when the request comes from one of {@code gateway.rate-limit.trusted-proxies}; the
     * deprecated {@code trust-forwarded-for=true} adds the private and loopback networks to that list.
     */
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

    /** Suspicious URLs ("//", "/../", %2F ...) are answered with a JSON 400 before routing. */
    @Bean
    public MalformedPathWebFilter malformedPathWebFilter(GlobalCorsProperties globalCorsProperties) {
        UrlBasedCorsConfigurationSource cors = new UrlBasedCorsConfigurationSource();
        cors.setCorsConfigurations(globalCorsProperties.getCorsConfigurations());
        return new MalformedPathWebFilter(cors);
    }

    /** Removes duplicate CORS headers from responses (used instead of the DedupeResponseHeader filter). */
    @Bean
    public CorsResponseHeaderDedupeGlobalFilter corsResponseHeaderDedupeGlobalFilter() {
        return new CorsResponseHeaderDedupeGlobalFilter();
    }

    /**
     * The circuit breaker and timeout used by every route.
     * <ul>
     * <li>The timeout is longer than the HTTP client's response timeout (30 s), so a slow but healthy call is
     * not cut off.</li>
     * <li>"No instance registered" ({@link NotFoundException}) still gets the 503 fallback but is not counted as
     * a failure, so the breaker does not stay open after a service that was still starting has registered.</li>
     * </ul>
     */
    @Bean
    public Customizer<ReactiveResilience4JCircuitBreakerFactory> defaultCircuitBreakerCustomizer(
            GatewayProperties properties) {
        GatewayProperties.CircuitBreaker settings = properties.getCircuitBreaker();
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .timeLimiterConfig(TimeLimiterConfig.custom()
                        .timeoutDuration(settings.getTimeout())
                        .cancelRunningFuture(true)
                        .build())
                .circuitBreakerConfig(CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(settings.getSlidingWindowSize())
                        .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
                        .failureRateThreshold(settings.getFailureRateThreshold())
                        .waitDurationInOpenState(settings.getWaitDurationInOpenState())
                        .permittedNumberOfCallsInHalfOpenState(3)
                        .automaticTransitionFromOpenToHalfOpenEnabled(true)
                        .ignoreExceptions(NotFoundException.class)
                        .build())
                .build());
    }
}
