package com.example.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AuthRateLimitGlobalFilterTest {

    private final AtomicInteger passed = new AtomicInteger();
    private final GatewayFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };
    private final AuthRateLimitGlobalFilter filter = limiter(ClientIpResolver.trustingNobody());

    private static AuthRateLimitGlobalFilter limiter(ClientIpResolver resolver) {
        return new AuthRateLimitGlobalFilter(new TokenBucketRateLimiter(3, Duration.ofMinutes(1), 100, () -> 0L), true,
                List.of("/api/auth/login", "/api/auth/signup"), resolver);
    }

    private MockServerWebExchange post(String rawPath, String ip) {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.POST, URI.create(rawPath))
                .remoteAddress(new InetSocketAddress(ip, 40000)).build());
        filter.filter(ex, chain).block();
        return ex;
    }

    private MockServerWebExchange loginVia(AuthRateLimitGlobalFilter f, String peer, String xff) {
        MockServerWebExchange ex = MockServerWebExchange.from(MockServerHttpRequest.post("/api/auth/login")
                .remoteAddress(new InetSocketAddress(peer, 40000))
                .header("X-Forwarded-For", xff).build());
        f.filter(ex, chain).block();
        return ex;
    }

    @Test
    void loginIsLimitedPerClientIp() {
        for (int i = 0; i < 3; i++) {
            assertThat(post("/api/auth/login", "10.0.0.1").getResponse().getStatusCode()).isNull();
        }
        MockServerWebExchange limited = post("/api/auth/login", "10.0.0.1");
        assertThat(limited.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("20");
        assertThat(limited.getResponse().getBodyAsString().block()).contains("\"status\":429");
        assertThat(passed.get()).isEqualTo(3);

        assertThat(post("/api/auth/login", "10.0.0.2").getResponse().getStatusCode()).isNull();
    }

    @Test
    void otherPathsAndPreflightAreNotLimited() {
        for (int i = 0; i < 10; i++) {
            post("/api/users", "10.0.0.1");
            MockServerWebExchange preflight = MockServerWebExchange.from(MockServerHttpRequest
                    .options("/api/auth/login").remoteAddress(new InetSocketAddress("10.0.0.1", 1)).build());
            filter.filter(preflight, chain).block();
        }
        assertThat(passed.get()).isEqualTo(20);
    }

    @Test
    void encodedOrDecoratedLoginPathsShareTheSameBucket() {
        post("/api/auth/login", "10.0.0.3");
        post("/api/auth/%6Cogin", "10.0.0.3");
        post("/api/auth//login/", "10.0.0.3");
        MockServerWebExchange limited = post("/api/auth/login;jsessionid=1", "10.0.0.3");

        assertThat(limited.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(passed.get()).isEqualTo(3);
        assertThat(AuthRateLimitGlobalFilter.normalizedPath(MockServerHttpRequest
                .method(HttpMethod.POST, URI.create("/api/auth/%6Cogin;x=1/")).build())).isEqualTo("/api/auth/login");
    }

    @Test
    void forwardedForIsIgnoredUnlessThePeerIsATrustedProxy() {
        MockServerHttpRequest req = MockServerHttpRequest.post("/api/auth/login")
                .remoteAddress(new InetSocketAddress("10.0.0.9", 1))
                .header("X-Forwarded-For", "203.0.113.7, 198.51.100.4").build();
        assertThat(filter.clientIp(req)).isEqualTo("10.0.0.9");
        assertThat(limiter(new ClientIpResolver(List.of("10.0.0.10"))).clientIp(req)).isEqualTo("10.0.0.9");

        // From a trusted proxy: the hop it appended (right-most), never the client-written left-most one.
        AuthRateLimitGlobalFilter behindProxy = limiter(new ClientIpResolver(List.of("10.0.0.0/24")));
        assertThat(behindProxy.clientIp(req)).isEqualTo("198.51.100.4");
    }

    @Test
    void spoofedForwardedForCannotDodgeTheLimitBehindATrustedProxy() {
        // nginx appends the real client (203.0.113.66) to whatever the attacker sent.
        AuthRateLimitGlobalFilter behindProxy = limiter(new ClientIpResolver(List.of("172.28.0.10")));
        for (int i = 0; i < 3; i++) {
            assertThat(loginVia(behindProxy, "172.28.0.10", "10.66.0." + i + ", 203.0.113.66")
                    .getResponse().getStatusCode()).isNull();
        }
        MockServerWebExchange limited = loginVia(behindProxy, "172.28.0.10", "10.66.0.99, 203.0.113.66");
        assertThat(limited.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(passed.get()).isEqualTo(3);
    }

    @Test
    void clientsBehindTheSameTrustedProxyHaveSeparateBuckets() {
        AuthRateLimitGlobalFilter behindProxy = limiter(new ClientIpResolver(List.of("172.28.0.10")));
        for (int i = 0; i < 3; i++) {
            loginVia(behindProxy, "172.28.0.10", "198.51.100.1");
        }
        assertThat(loginVia(behindProxy, "172.28.0.10", "198.51.100.1").getResponse().getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        // Another user behind the same nginx is not locked out.
        assertThat(loginVia(behindProxy, "172.28.0.10", "198.51.100.2").getResponse().getStatusCode()).isNull();
    }
}
