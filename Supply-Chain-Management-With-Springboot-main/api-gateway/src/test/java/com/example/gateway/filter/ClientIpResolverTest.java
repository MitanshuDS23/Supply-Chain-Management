package com.example.gateway.filter;

import com.example.gateway.config.GatewayConfig;
import com.example.gateway.config.GatewayProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClientIpResolverTest {

    private static MockServerHttpRequest.BaseBuilder<?> from(String peer) {
        return MockServerHttpRequest.post("/api/auth/login").remoteAddress(new InetSocketAddress(peer, 40000));
    }

    @Test
    void withoutTrustedProxiesThePeerIsTheClient() {
        ClientIpResolver resolver = ClientIpResolver.trustingNobody();
        assertThat(resolver.hasTrustedProxies()).isFalse();
        assertThat(resolver.resolve(from("172.28.0.10").header("X-Real-IP", "203.0.113.5")
                .header("X-Forwarded-For", "203.0.113.5").build())).isEqualTo("172.28.0.10");
    }

    @Test
    void realIpWinsOverForwardedForFromATrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("172.28.0.10"));
        assertThat(resolver.resolve(from("172.28.0.10").header("X-Real-IP", "203.0.113.5")
                .header("X-Forwarded-For", "198.51.100.1, 198.51.100.2").build())).isEqualTo("203.0.113.5");
        assertThat(resolver.resolve(from("172.28.0.10")
                .header("X-Forwarded-For", "198.51.100.1, 198.51.100.2").build())).isEqualTo("198.51.100.2");
    }

    @Test
    void rightMostHopAcrossSeveralHeaderLines() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("172.28.0.10"));
        assertThat(resolver.resolve(from("172.28.0.10")
                .header("X-Forwarded-For", "1.1.1.1, 2.2.2.2", "198.51.100.9").build())).isEqualTo("198.51.100.9");
    }

    @Test
    void invalidForwardedValuesFallBackToThePeer() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("172.28.0.10"));
        for (String value : List.of("evil.example", "unknown", "1.2.3.999", "", "1.2.3.4, ", "_hidden", "deadbeef")) {
            assertThat(resolver.resolve(from("172.28.0.10").header("X-Forwarded-For", value).build()))
                    .as(value).isEqualTo("172.28.0.10");
        }
        // An unusable X-Real-IP falls back to X-Forwarded-For.
        assertThat(resolver.resolve(from("172.28.0.10").header("X-Real-IP", "localhost")
                .header("X-Forwarded-For", "198.51.100.7").build())).isEqualTo("198.51.100.7");
    }

    @Test
    void parsesOnlyIpLiteralsWithOptionalPortOrBrackets() {
        assertThat(ClientIpResolver.parseAddress(" 203.0.113.5 ").getHostAddress()).isEqualTo("203.0.113.5");
        assertThat(ClientIpResolver.parseAddress("203.0.113.5:443").getHostAddress()).isEqualTo("203.0.113.5");
        assertThat(ClientIpResolver.parseAddress("2001:db8::1")).isEqualTo(ClientIpResolver.parseAddress("[2001:db8:0::1]:8443"));
        assertThat(ClientIpResolver.parseAddress("::ffff:10.1.2.3").getHostAddress()).isEqualTo("10.1.2.3");
        assertThat(ClientIpResolver.parseAddress("example.com")).isNull();
        assertThat(ClientIpResolver.parseAddress("abc")).isNull();
        assertThat(ClientIpResolver.parseAddress("fe80::1%eth0")).isNull();
        assertThat(ClientIpResolver.parseAddress("1:2:3")).isNull();
    }

    @Test
    void cidrRangesAndIpv6() throws Exception {
        ClientIpResolver resolver = new ClientIpResolver(List.of(" 10.0.0.0/8 ", "172.16.0.0/12", "fd00::/8", ""));
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("10.255.1.2"))).isTrue();
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("172.31.255.255"))).isTrue();
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("172.32.0.1"))).isFalse();
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("11.0.0.1"))).isFalse();
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("fd12::5"))).isTrue();
        assertThat(resolver.isTrustedProxy(InetAddress.getByName("fe80::5"))).isFalse();

        assertThat(resolver.resolve(from("fd12::5").header("X-Forwarded-For", "2001:db8::7").build()))
                .isEqualTo("2001:db8:0:0:0:0:0:7");
    }

    @Test
    void deprecatedTrustForwardedForTrustsPrivateAndLoopbackPeersOnly() {
        ClientIpResolver legacy = ClientIpResolver.of(List.of(), true);
        assertThat(legacy.resolve(from("192.168.1.20").header("X-Forwarded-For", "203.0.113.8").build()))
                .isEqualTo("203.0.113.8");
        assertThat(legacy.resolve(from("127.0.0.1").header("X-Real-IP", "203.0.113.9").build()))
                .isEqualTo("203.0.113.9");
        assertThat(legacy.resolve(from("198.51.100.3").header("X-Forwarded-For", "203.0.113.8").build()))
                .isEqualTo("198.51.100.3");
        assertThat(ClientIpResolver.of(List.of("198.51.100.3"), false)
                .resolve(from("192.168.1.20").header("X-Forwarded-For", "203.0.113.8").build()))
                .isEqualTo("192.168.1.20");
    }

    @Test
    void gatewayConfigWiresTrustedProxiesAndTheDeprecatedSwitch() {
        GatewayProperties props = new GatewayProperties();
        assertThat(new GatewayConfig().clientIpResolver(props).hasTrustedProxies()).isFalse();

        props.getRateLimit().setTrustedProxies(List.of("172.28.0.10"));
        assertThat(new GatewayConfig().clientIpResolver(props).trustedProxies()).containsExactly("172.28.0.10");

        props.getRateLimit().setTrustForwardedFor(true);
        assertThat(new GatewayConfig().clientIpResolver(props).trustedProxies())
                .startsWith("172.28.0.10").containsAll(ClientIpResolver.PRIVATE_NETWORKS);
    }

    @Test
    void invalidTrustedProxyFailsFast() {
        for (String bad : List.of("nginx", "10.0.0.0/33", "10.0.0.1:80", "300.1.1.1", "10.0.0.0/", "::1/129")) {
            assertThatThrownBy(() -> new ClientIpResolver(List.of(bad))).as(bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid trusted proxy");
        }
    }

    @Test
    void unknownPeer() {
        assertThat(ClientIpResolver.trustingNobody().resolve(MockServerHttpRequest.get("/").build())).isEqualTo("unknown");
    }
}
