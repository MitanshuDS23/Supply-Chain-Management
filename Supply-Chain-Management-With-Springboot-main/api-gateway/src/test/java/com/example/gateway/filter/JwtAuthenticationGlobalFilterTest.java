package com.example.gateway.filter;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtProperties;
import com.example.common.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class JwtAuthenticationGlobalFilterTest {

    private final JwtService jwtService = new JwtService(testJwtProperties());
    private final JwtAuthenticationGlobalFilter filter = new JwtAuthenticationGlobalFilter(jwtService, true);
    private final AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.set(exchange.getRequest());
        return Mono.empty();
    };

    private MockServerWebExchange run(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, chain).block();
        return exchange;
    }

    private String token(String user, String... roles) {
        return jwtService.generateToken(user, user + "@scm.local", List.of(roles));
    }

    private JsonNode body(MockServerWebExchange exchange) throws Exception {
        return new ObjectMapper().readTree(exchange.getResponse().getBodyAsString().block());
    }

    @Test
    void loginAndSignupArePublic() {
        run(MockServerHttpRequest.post("/api/auth/login").build());
        assertThat(forwarded.get()).isNotNull();

        forwarded.set(null);
        MockServerWebExchange ex = run(MockServerHttpRequest.post("/api/auth/signup").build());
        assertThat(forwarded.get()).isNotNull();
        assertThat(ex.getResponse().getStatusCode()).isNull();
    }

    @Test
    void preflightAndHealthArePublic() {
        run(MockServerHttpRequest.options("/api/orders/5").build());
        assertThat(forwarded.get()).isNotNull();

        forwarded.set(null);
        run(MockServerHttpRequest.get("/actuator/health/liveness").build());
        assertThat(forwarded.get()).isNotNull();
    }

    @Test
    void onlyPostLoginIsPublic() {
        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/auth/login").build());
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void missingTokenIs401Json() throws Exception {
        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users").build());

        assertThat(forwarded.get()).isNull();
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
        JsonNode body = body(ex);
        assertThat(body.fieldNames()).toIterable()
                .containsExactly("timestamp", "status", "error", "message", "path");
        assertThat(body.get("status").asInt()).isEqualTo(401);
        assertThat(body.get("error").asText()).isEqualTo("Unauthorized");
        assertThat(body.get("message").asText()).isEqualTo(JwtAuthenticationGlobalFilter.MISSING_TOKEN);
        assertThat(body.get("path").asText()).isEqualTo("/api/users");
    }

    @Test
    void nonBearerAuthorizationIs401() {
        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Basic YWRtaW46QWRtaW5AMTIz").build());
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void tokenSignedWithAnotherKeyIs401() throws Exception {
        JwtProperties other = testJwtProperties();
        other.getJwt().setSecret("a-completely-different-secret-that-is-long-enough-1234");
        String forged = new JwtService(other).generateToken("admin", null, List.of("ADMIN"));

        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + forged).build());

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body(ex).get("message").asText()).isEqualTo(JwtAuthenticationGlobalFilter.INVALID_TOKEN);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void expiredTokenIs401() {
        JwtProperties props = testJwtProperties();
        props.getJwt().setExpirationMs(-60_000);
        String expired = new JwtService(props).generateToken("admin", null, List.of("ADMIN"));

        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired).build());

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void validTokenSetsIdentityHeadersAndKeepsAuthorization() {
        String token = token("alice", "MANAGER", "FINANCE");

        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).build());

        ServerHttpRequest out = forwarded.get();
        assertThat(out).isNotNull();
        assertThat(out.getHeaders().get(JwtAuthenticationGlobalFilter.USER_HEADER)).containsExactly("alice");
        assertThat(out.getHeaders().get(JwtAuthenticationGlobalFilter.ROLES_HEADER)).containsExactly("MANAGER,FINANCE");
        assertThat(out.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + token);
        AuthUser user = ex.getAttribute(JwtAuthenticationGlobalFilter.AUTH_USER_ATTR);
        assertThat(user).isNotNull();
        assertThat(user.username()).isEqualTo("alice");
        assertThat(ex.getResponse().getStatusCode()).isNull();
    }

    @Test
    void spoofedIdentityHeadersAreReplacedByTokenValues() {
        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("customer", "CUSTOMER"))
                .header(JwtAuthenticationGlobalFilter.USER_HEADER, "admin")
                .header("x-user-roles", "ADMIN")
                .build());

        HttpHeaders out = forwarded.get().getHeaders();
        assertThat(out.get(JwtAuthenticationGlobalFilter.USER_HEADER)).containsExactly("customer");
        assertThat(out.get(JwtAuthenticationGlobalFilter.ROLES_HEADER)).containsExactly("CUSTOMER");
        assertThat(ex.getResponse().getStatusCode()).isNull();
    }

    @Test
    void spoofedIdentityHeadersAreStrippedOnPublicPaths() {
        run(MockServerHttpRequest.post("/api/auth/login")
                .header(JwtAuthenticationGlobalFilter.USER_HEADER, "admin")
                .header(JwtAuthenticationGlobalFilter.ROLES_HEADER, "ADMIN")
                .build());

        HttpHeaders out = forwarded.get().getHeaders();
        assertThat(out.containsKey(JwtAuthenticationGlobalFilter.USER_HEADER)).isFalse();
        assertThat(out.containsKey(JwtAuthenticationGlobalFilter.ROLES_HEADER)).isFalse();
    }

    @Test
    void lowerCaseBearerSchemeIsAccepted() {
        run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "bearer " + token("admin", "ADMIN")).build());
        assertThat(forwarded.get()).isNotNull();
    }

    @Test
    void serviceTokensAreRejectedAtTheEdge() {
        MockServerWebExchange ex = run(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateServiceToken("order-service"))
                .build());
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();

        JwtAuthenticationGlobalFilter permissive = new JwtAuthenticationGlobalFilter(jwtService, false);
        MockServerWebExchange ex2 = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateServiceToken("order-service"))
                .build());
        permissive.filter(ex2, chain).block();
        assertThat(forwarded.get()).isNotNull();
    }

    @Test
    void runsBeforeRoutingFilters() {
        assertThat(filter.getOrder()).isLessThan(0);
    }

    /** JWT settings with a test-only secret (production code has no default secret). */
    static com.example.common.security.JwtProperties testJwtProperties() {
        com.example.common.security.JwtProperties props = new com.example.common.security.JwtProperties();
        props.getJwt().setSecret("test-only-jwt-secret-for-unit-tests-0123456789");
        return props;
    }
}
