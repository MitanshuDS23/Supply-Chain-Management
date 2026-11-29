package com.example.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The gateway's own settings (the "gateway" section of application.yml):
 * <pre>
 * gateway.security.reject-service-tokens=true      # SERVICE tokens are internal-only
 * gateway.rate-limit.requests-per-minute=20        # per client IP and auth endpoint
 * gateway.rate-limit.trusted-proxies=172.28.0.10   # proxies whose X-Real-IP / X-Forwarded-For is believed
 * gateway.circuit-breaker.timeout=35s              # time limiter (> httpclient response-timeout)
 * </pre>
 */
@ConfigurationProperties(prefix = "gateway")
@Getter
public class GatewayProperties {

    private final Security security = new Security();
    private final RateLimit rateLimit = new RateLimit();
    private final CircuitBreaker circuitBreaker = new CircuitBreaker();

    @Getter
    @Setter
    public static class Security {
        /**
         * Refuse tokens with the SERVICE role at the gateway. Services create them for calls between
         * themselves; those calls never go through the gateway.
         */
        private boolean rejectServiceTokens = true;
    }

    @Getter
    @Setter
    public static class RateLimit {
        private boolean enabled = true;
        private int requestsPerMinute = 20;
        private List<String> paths = new ArrayList<>(List.of("/api/auth/login", "/api/auth/signup"));
        /** How many clients are remembered before idle ones are dropped. */
        private int maxTrackedClients = 10_000;
        /**
         * IP addresses or CIDR ranges of reverse proxies that are allowed to report the client IP. Only when the
         * request comes from one of them is the client taken from X-Real-IP, else from the right-most
         * X-Forwarded-For element. Empty (default): those headers are ignored.
         */
        private List<String> trustedProxies = new ArrayList<>();
        /**
         * Deprecated: use {@link #trustedProxies}. {@code true} also trusts every address in the private and
         * loopback networks ({@link com.example.gateway.filter.ClientIpResolver#PRIVATE_NETWORKS}) as a proxy.
         */
        private boolean trustForwardedFor = false;
    }

    @Getter
    @Setter
    public static class CircuitBreaker {
        /** Must be longer than spring.cloud.gateway.httpclient.response-timeout so slow but healthy calls finish. */
        private Duration timeout = Duration.ofSeconds(35);
        private int slidingWindowSize = 20;
        private int minimumNumberOfCalls = 10;
        private float failureRateThreshold = 50f;
        private Duration waitDurationInOpenState = Duration.ofSeconds(10);
    }
}
