package com.example.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** The "gateway" section of application.yml, one inner class per sub-section; the values here are the defaults. */
@ConfigurationProperties(prefix = "gateway")
@Getter
public class GatewayProperties {

    private final Security security = new Security();
    private final RateLimit rateLimit = new RateLimit();
    private final CircuitBreaker circuitBreaker = new CircuitBreaker();

    @Getter
    @Setter
    public static class Security {
        /** Refuse SERVICE tokens: services use them only for calls between themselves, never through the gateway. */
        private boolean rejectServiceTokens = true;
    }

    @Getter
    @Setter
    public static class RateLimit {
        private boolean enabled = true;
        /** Allowed calls per minute, per client IP and limited path. */
        private int requestsPerMinute = 20;
        /** The limited paths (exact match, after AuthRateLimitGlobalFilter.normalizedPath). */
        private List<String> paths = new ArrayList<>(List.of("/api/auth/login", "/api/auth/signup"));
        /** Above this many client/path pairs, idle ones are removed more often (up to once a second). */
        private int maxTrackedClients = 10_000;
        /**
         * Reverse proxies (IP addresses or CIDR ranges) whose X-Real-IP / X-Forwarded-For is believed, see
         * ClientIpResolver. Empty (default): those headers are ignored.
         */
        private List<String> trustedProxies = new ArrayList<>();
        /** Deprecated: use trustedProxies. true also trusts the private and loopback networks as proxies. */
        private boolean trustForwardedFor = false;
    }

    /**
     * Defaults: a route's breaker looks at its last 20 calls (it needs at least 10), opens when at least half of
     * them failed and tries the service again after 10 seconds.
     */
    @Getter
    @Setter
    public static class CircuitBreaker {
        /** Must be longer than spring.cloud.gateway.httpclient.response-timeout. */
        private Duration timeout = Duration.ofSeconds(35);
        private int slidingWindowSize = 20;
        private int minimumNumberOfCalls = 10;
        private float failureRateThreshold = 50f;
        private Duration waitDurationInOpenState = Duration.ofSeconds(10);
    }
}
