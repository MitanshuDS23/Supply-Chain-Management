package com.example.shipment.service;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtProperties;
import com.example.common.security.JwtService;
import com.example.common.security.Roles;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderClient;
import com.example.shipment.client.OrderDto;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.cloud.openfeign.FeignClientProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real Feign client against a local stub that answers like order-service: the SERVICE token addressed to
 * "order-service", decoding of the Order JSON, the ship gate's 2xx/409/5xx handling, a ship request that times
 * out while order-service goes on to ship the order (R-SHIPGATE), and the configured timeouts. This test gives
 * the client a read timeout of {@value #READ_TIMEOUT_MS} ms (production: 5 s) so the timeouts stay quick.
 */
@SpringBootTest(classes = OrderGatewayWiringTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.cloud.openfeign.client.config.shipmentOrderClient.read-timeout="
                + OrderGatewayWiringTest.READ_TIMEOUT_MS)
class OrderGatewayWiringTest {

    static final int READ_TIMEOUT_MS = 1000;
    /** How long the stub's ship gate takes when it is "waiting for the order row lock": past the read timeout. */
    private static final long SLOW_GATE_MS = 3 * READ_TIMEOUT_MS;

    private static final String ORDER_7 = "{\"id\":7,\"customerid\":\"customer\",\"producerid\":null,"
            + "\"deliveryboyid\":null,\"status\":\"CONFIRMED\",\"orderDate\":\"2026-11-16T09:00:00Z\","
            + "\"totalAmount\":8.50,\"shippingAddress\":\"221B Baker Street, London\",\"notes\":null,"
            + "\"items\":[{\"id\":1,\"orderId\":7,\"productId\":29,\"productName\":\"Milk\",\"quantity\":2,"
            + "\"unitPrice\":4.25,\"totalPrice\":8.50}]}";

    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static final List<String> queries = new CopyOnWriteArrayList<>();
    private static final List<String> authorizations = new CopyOnWriteArrayList<>();
    private static HttpServer server;
    private static ExecutorService stubThreads;

    @Configuration
    @EnableFeignClients(clients = OrderClient.class)
    @ImportAutoConfiguration({JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
            FeignAutoConfiguration.class})
    @Import(OrderGateway.class)
    static class Config {
        @Bean
        JwtService jwtService() {
            return new JwtService(testJwtProperties());
        }
    }

    @DynamicPropertySource
    static void orderServiceStub(DynamicPropertyRegistry registry) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/orders", OrderGatewayWiringTest::answer);
        // one thread per exchange: a slow ship gate must not hold up the read-back that follows it
        stubThreads = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "order-service-stub");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(stubThreads);
        server.start();
        registry.add("clients.order-service.url",
                () -> "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        if (server != null) {
            server.stop(0);
        }
        if (stubThreads != null) {
            stubThreads.shutdownNow();
        }
    }

    private static String order(long id, String status) {
        return ORDER_7.replace("\"id\":7,", "\"id\":" + id + ",").replace("CONFIRMED", status);
    }

    private static void answer(HttpExchange exchange) throws IOException {
        String call = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
        requests.add(call);
        queries.add(String.valueOf(exchange.getRequestURI().getRawQuery()));
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        exchange.getRequestBody().readAllBytes();
        int status = 200;
        String body;
        switch (call) {
            case "GET /orders/7" -> body = ORDER_7;
            case "PUT /orders/7/ship" ->
                    body = "{\"message\":\"Order 7 shipped\",\"order\":" + order(7, "SHIPPED") + "}";
            case "PUT /orders/9/ship" -> {
                status = 409;
                body = "{\"status\":409,\"error\":\"Conflict\",\"message\":\"Order 9 is CANCELLED and cannot be shipped\","
                        + "\"path\":\"/orders/9/ship\"}";
            }
            case "GET /orders/8", "PUT /orders/8/ship" -> {
                status = 404;
                body = "{\"status\":404,\"error\":\"Not Found\",\"message\":\"Order 8 not found\"}";
            }
            // the gate answers after the client gave up (it waited for the order row lock), then ships the order
            case "PUT /orders/11/ship", "PUT /orders/12/ship" -> {
                pause(SLOW_GATE_MS);
                body = "{\"message\":\"Order shipped\"}";
            }
            case "GET /orders/11" -> body = order(11, "SHIPPED");
            case "GET /orders/12" -> body = order(12, "CONFIRMED");
            case "GET /orders/13" -> body = order(13, "DELIVERED");
            case "PUT /orders/14/ship" -> {
                status = 502;
                body = "<html><body>Bad Gateway</body></html>";
            }
            case "GET /orders/14" -> body = order(14, "CANCELLED");
            case "PUT /orders/15/ship" -> {
                // what Spring Cloud LoadBalancer answers itself when no order-service instance is registered
                status = 503;
                body = "Load balancer does not contain an instance for the service order-service";
            }
            default -> {
                status = 500;
                body = "{\"status\":500,\"message\":\"Unexpected server error\"}";
            }
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Autowired
    private OrderGateway gateway;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private FeignClientProperties feignProperties;

    @BeforeEach
    void reset() {
        requests.clear();
        queries.clear();
        authorizations.clear();
    }

    private void assertServiceTokensForOrderService() {
        assertThat(authorizations).isNotEmpty().allSatisfy(authorization -> {
            assertThat(authorization).startsWith("Bearer ");
            AuthUser caller = jwtService.parse(authorization.substring(7), "order-service");
            assertThat(caller.username()).isEqualTo("shipment-service");
            assertThat(caller.roles()).containsExactly(Roles.SERVICE);
        });
    }

    @Test
    void readsTheOrderWithAServiceTokenAddressedToOrderService() {
        OrderDto order = gateway.requireOrder(7L);

        assertThat(order).isEqualTo(new OrderDto(7L, "customer", "CONFIRMED", "221B Baker Street, London"));
        assertThat(requests).containsExactly("GET /orders/7");
        assertServiceTokensForOrderService();
        assertThatThrownBy(() -> jwtService.parse(authorizations.get(0).substring(7), "billing-service"))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void unknownOrderIs400() {
        assertThatThrownBy(() -> gateway.requireOrder(8L))
                .isInstanceOf(BadRequestException.class).hasMessage("Unknown order 8");
        assertThat(gateway.findOrder(8L)).isEqualTo(Optional.empty());
    }

    @Test
    void shipGateAcceptsA2xxAndPassesTheDeliveryAgent() {
        gateway.shipOrder(7L, "delivery");
        gateway.shipOrder(7L, null);

        assertThat(requests).containsExactly("PUT /orders/7/ship", "PUT /orders/7/ship");
        assertThat(queries).containsExactly("deliveryAgentId=delivery", "null");
        assertServiceTokensForOrderService();
    }

    @Test
    void shipGateTurns409And404Into409() {
        assertThatThrownBy(() -> gateway.shipOrder(9L, "delivery"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 9 is CANCELLED; the shipment cannot be dispatched");
        assertThatThrownBy(() -> gateway.shipOrder(8L, "delivery"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 8 is unknown; the shipment cannot be dispatched");
        assertThat(requests).containsExactly("PUT /orders/9/ship", "PUT /orders/8/ship"); // definite: no read-back
    }

    @Test
    void shipGateServerErrorWithAnUnreadableOrderIs503SayingTheOrderMayBeShipped() {
        assertThatThrownBy(() -> gateway.shipOrder(10L, "delivery"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("order 10 may already be SHIPPED")
                .hasMessageContaining("Retry the dispatch");
        assertThat(requests).containsExactly("PUT /orders/10/ship", "GET /orders/10");
        assertThatThrownBy(() -> gateway.requireOrder(10L)).isInstanceOf(ServiceUnavailableException.class);
    }

    /** R-SHIPGATE: the gate commits SHIPPED after shipment-service's read timeout; the read-back sees it. */
    @Test
    void shipRequestThatTimesOutIsSettledByReadingTheOrderBack() {
        long started = System.nanoTime();

        gateway.shipOrder(11L, "delivery"); // returns normally: the order is SHIPPED

        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertThat(requests).containsExactly("PUT /orders/11/ship", "GET /orders/11");
        assertThat(elapsedMs).as("gave up at the read timeout, not when the gate answered").isLessThan(SLOW_GATE_MS);
        assertServiceTokensForOrderService();
    }

    @Test
    void shipRequestThatTimesOutWhileTheOrderIsStillConfirmedIs503() {
        assertThatThrownBy(() -> gateway.shipOrder(12L, "delivery"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Dispatch outcome unknown: order-service did not confirm the ship request and order 12"
                        + " is still CONFIRMED; the shipment was not dispatched. Please retry");
        assertThat(requests).containsExactly("PUT /orders/12/ship", "GET /orders/12");
    }

    @Test
    void shipGateServerErrorIsSettledByTheOrdersStatus() {
        gateway.shipOrder(13L, "delivery"); // 500, then the order reads back DELIVERED
        assertThat(requests).containsExactly("PUT /orders/13/ship", "GET /orders/13");

        assertThatThrownBy(() -> gateway.shipOrder(14L, "delivery")) // 502, then CANCELLED
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 14 is CANCELLED; the shipment cannot be dispatched");
    }

    @Test
    void noOrderServiceInstanceIs503WithoutAReadBack() {
        assertThatThrownBy(() -> gateway.shipOrder(15L, "delivery"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("order-service is unavailable; the shipment was not dispatched. Please retry");
        assertThat(requests).containsExactly("PUT /orders/15/ship");
    }

    @Test
    void orderServiceCallsFailFast() {
        FeignClientProperties.FeignClientConfiguration defaults = feignProperties.getConfig().get("default");
        assertThat(defaults.getConnectTimeout()).isEqualTo(2000);
        assertThat(defaults.getReadTimeout()).isEqualTo(5000);
    }

    /** JWT settings with a test-only secret (production code has no default secret). */
    static com.example.common.security.JwtProperties testJwtProperties() {
        com.example.common.security.JwtProperties props = new com.example.common.security.JwtProperties();
        props.getJwt().setSecret("test-only-jwt-secret-for-unit-tests-0123456789");
        return props;
    }
}
