package com.example.gateway;

import com.example.common.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The gateway as deployed (application.yml routes, default filters, CORS) in front of a stub product-service
 * that behaves like a Spring service with the default origin list: CORS headers for an allowed Origin, 403
 * "Invalid CORS request" for any other Origin, and Vary on every response. order-service has no instance, so its
 * route always takes the circuit-breaker fallback.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "CORS_ALLOWED_ORIGINS=http://localhost:3000,http://scm.example.com:3000",
        // the test client plays the reverse proxy
        "AUTH_RATE_LIMIT_TRUSTED_PROXIES=127.0.0.1, ::1",
        "AUTH_RATE_LIMIT_PER_MINUTE=2",
})
@ExtendWith(OutputCaptureExtension.class)
class GatewayEdgeIntegrationTest {

    record Received(String method, String path, Map<String, List<String>> headers) {
    }

    private static final Set<String> SERVICE_ALLOWED_ORIGINS = Set.of("http://localhost:3000", "http://localhost:3001");
    private static final List<Received> received = new CopyOnWriteArrayList<>();
    private static final HttpServer productService = startProductService();

    @DynamicPropertySource
    static void productServiceInstance(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://127.0.0.1:" + productService.getAddress().getPort());
    }

    @AfterAll
    static void stopProductService() {
        productService.stop(0);
    }

    @LocalServerPort
    private int port;
    @Autowired
    private WebTestClient client;
    @Autowired
    private JwtService jwtService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void clearReceived() {
        received.clear();
    }

    private URI url(String rawPath) {
        return URI.create("http://localhost:" + port + rawPath);
    }

    private String bearer() {
        return "Bearer " + jwtService.generateToken("manager", "manager@scm.local", List.of("MANAGER"));
    }

    // ------------------------------------------------------------------ OPS-1: CORS only at the gateway

    @Test
    void allowedOriginGetsTheGatewayCorsHeadersOnceAndTheServiceSeesNoOrigin() {
        EntityExchangeResult<String> result = client.get().uri(url("/api/products/1"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult();

        HttpHeaders headers = result.getResponseHeaders();
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).containsExactly("http://localhost:3000");
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).containsExactly("true");
        assertThat(headers.getAccessControlExposeHeaders()).contains("X-Request-Id", "Retry-After");
        assertThat(headers.get(HttpHeaders.VARY)).doesNotHaveDuplicates().contains("Origin");

        assertThat(received).hasSize(1);
        Received forwarded = received.get(0);
        assertThat(forwarded.path()).isEqualTo("/products/1");
        assertThat(forwarded.headers()).doesNotContainKey(HttpHeaders.ORIGIN);
        assertThat(forwarded.headers().get("X-User-Name")).containsExactly("manager");
    }

    @Test
    void originsFromCorsAllowedOriginsWorkEndToEnd() {
        // The service's own list only has localhost:3000/3001: with Origin forwarded it would answer 403.
        client.post().uri(url("/api/products"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .header(HttpHeaders.ORIGIN, "http://scm.example.com:3000")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"name\":\"Widget\"}")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://scm.example.com:3000");

        assertThat(received).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo("POST");
            assertThat(r.headers()).doesNotContainKey(HttpHeaders.ORIGIN);
        });
    }

    @Test
    void sameOriginRequestsFromAnyHostAreNotCorsRequests() {
        // What nginx forwards for the UI when Host keeps the port: Origin equals the request's own origin.
        client.post().uri(url("/api/products"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .header(HttpHeaders.ORIGIN, "http://localhost:" + port)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}")
                .exchange()
                .expectStatus().isOk();
        assertThat(received).singleElement().satisfies(r -> assertThat(r.headers()).doesNotContainKey(HttpHeaders.ORIGIN));
    }

    @Test
    void preflightIsAnsweredByTheGatewayAndNeverForwarded() {
        EntityExchangeResult<byte[]> result = client.options().uri(url("/api/products/1"))
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PUT")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .exchange()
                .expectStatus().isOk()
                .expectBody().returnResult();

        HttpHeaders headers = result.getResponseHeaders();
        assertThat(headers.get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).containsExactly("http://localhost:3000");
        assertThat(headers.getAccessControlAllowMethods()).extracting(Object::toString).contains("PUT");
        assertThat(headers.getAccessControlAllowCredentials()).isTrue();
        assertThat(received).isEmpty();
    }

    @Test
    void foreignOriginIsRejectedByTheGateway() {
        client.get().uri(url("/api/products/1"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .header(HttpHeaders.ORIGIN, "http://evil.example")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
        assertThat(received).isEmpty();
    }

    // ------------------------------------------------------------------ OPS-5: fallback without exceptions

    @Test
    void circuitBreakerFallbackAnswers503JsonWithoutAnException(CapturedOutput output) throws Exception {
        String marker = "=== fallback check " + System.nanoTime() + " ===";
        System.out.println(marker);

        EntityExchangeResult<String> result = client.get().uri(url("/api/orders/42"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header("X-Request-Id", "fallback-check-42")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().valueEquals("X-Request-Id", "fallback-check-42")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000")
                .expectBody(String.class).returnResult();

        JsonNode body = mapper.readTree(result.getResponseBody());
        assertThat(body.fieldNames()).toIterable().containsExactly("timestamp", "status", "error", "message", "path");
        assertThat(body.get("status").asInt()).isEqualTo(503);
        assertThat(body.get("error").asText()).isEqualTo("Service Unavailable");
        assertThat(body.get("message").asText()).isEqualTo("order-service is temporarily unavailable");
        assertThat(body.get("path").asText()).isEqualTo("/api/orders/42");

        // The access-log line is written when the exchange has finished, after any error handling.
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!output.getOut().contains("requestId=fallback-check-42") && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        String log = output.getOut().substring(output.getOut().lastIndexOf(marker));
        assertThat(log).contains("requestId=fallback-check-42").contains("status=503")
                .contains("Fallback for order-service")
                .doesNotContain("UnsupportedOperationException")
                .doesNotContain("Error finishing response")
                .doesNotContain(" ERROR ");
    }

    // ------------------------------------------------------------------ OPS-2: client IP from a trusted proxy

    @Test
    void loginRateLimitIsPerClientReportedByTheTrustedProxy(CapturedOutput output) throws Exception {
        for (int i = 0; i < 2; i++) {
            login("203.0.113.10", "10.66.0." + i + ", 203.0.113.10").expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        login("203.0.113.10", "203.0.113.10").expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
                .expectHeader().exists(HttpHeaders.RETRY_AFTER);
        // Another user behind the same proxy has their own bucket.
        login("203.0.113.11", "203.0.113.11").expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!output.getOut().contains("client=203.0.113.11") && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(output.getOut()).containsPattern("path=/api/auth/login status=429 .* client=203\\.0\\.113\\.10 proxy=");
    }

    private WebTestClient.ResponseSpec login(String realIp, String forwardedFor) {
        return client.post().uri(url("/api/auth/login"))
                .header("X-Real-IP", realIp)
                .header("X-Forwarded-For", forwardedFor)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"username\":\"x\",\"password\":\"y\"}")
                .exchange();
    }

    // ------------------------------------------------------------------ CC-10 / CC-12: malformed URLs

    @Test
    void gatewayErrorsAreJsonForHtmlAndXmlClients() {
        for (String accept : new String[] { "text/html", "application/xml", "*/*" }) {
            client.get().uri("/api/no-such-route/1").header("Accept", accept)
                    .exchange()
                    .expectStatus().isNotFound()
                    .expectHeader().contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON)
                    .expectBody()
                    .jsonPath("$.status").isEqualTo(404)
                    .jsonPath("$.message").value(m -> org.assertj.core.api.Assertions.assertThat((String) m)
                            .startsWith("No route found for GET /api/no-such-route/1"));
        }
    }

    @Test
    void malformedUrlsAre400JsonBeforeRoutingAndAuthentication() throws Exception {
        for (String path : List.of("/api/products//1", "/api/products///1", "/api//products/1", "/api/auth//me",
                "/api/orders//my", "/api/products/./1", "/api/products/1%2F2", "/api/products/1;x=1")) {
            EntityExchangeResult<String> result = client.get().uri(url(path))
                    .header("X-Request-Id", "malformed-check")
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_JSON)
                    .expectHeader().valueEquals("X-Request-Id", "malformed-check")
                    .expectBody(String.class).returnResult();
            JsonNode body = mapper.readTree(result.getResponseBody());
            assertThat(body.get("message").asText()).as(path).isEqualTo("Malformed request URL");
            assertThat(body.get("path").asText()).as(path).isEqualTo(path);
        }
        assertThat(received).isEmpty();
    }

    @Test
    void normalisedUrlsAreStillRouted() {
        client.get().uri(url("/api/products/1?q=a%2Fb"))
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .exchange()
                .expectStatus().isOk();
        assertThat(received).singleElement().satisfies(r -> assertThat(r.path()).isEqualTo("/products/1"));
    }

    // ------------------------------------------------------------------ stub product-service

    private static HttpServer startProductService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, List.copyOf(values)));
                received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), headers));

                Headers out = exchange.getResponseHeaders();
                out.add(HttpHeaders.VARY, HttpHeaders.ORIGIN);
                out.add(HttpHeaders.VARY, HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD);
                out.add(HttpHeaders.VARY, HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS);
                String origin = exchange.getRequestHeaders().getFirst(HttpHeaders.ORIGIN);
                int status = 200;
                String body = "{\"id\":1,\"name\":\"Widget\"}";
                if (origin != null && !SERVICE_ALLOWED_ORIGINS.contains(origin)) {
                    status = 403;
                    body = "Invalid CORS request";
                } else if (origin != null) {
                    out.add(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
                    out.add(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                out.add(HttpHeaders.CONTENT_TYPE, status == 200 ? "application/json" : "text/plain");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
