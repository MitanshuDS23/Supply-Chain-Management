package com.example.shipment.web;

import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.dto.AssignShipmentRequest;
import com.example.shipment.dto.CreateShipmentRequest;
import com.example.shipment.dto.ShipmentResponse;
import com.example.shipment.dto.UpdateShipmentStatusRequest;
import com.example.shipment.service.ShipmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.expression.ExpressionUtils;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.util.SimpleMethodInvocation;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** Response bodies ({message, shipment}) and the endpoint roles, evaluated from the real annotations. */
@ExtendWith(MockitoExtension.class)
class ShipmentControllerTest {

    private static final String TN = "SHP-20261116-ABC123";

    @Mock
    private ShipmentService service;

    private ShipmentController controller;

    @BeforeEach
    void setUp() {
        controller = new ShipmentController(service);
    }

    private static ShipmentResponse shipment(ShipmentStatus status, String agent) {
        return new ShipmentResponse(5L, TN, 7L, "customer", "DHL", agent, "WH-NORTH", "221B Baker Street, London",
                status, null, null, null, null, null, List.of());
    }

    // ------------------------------------------------------------ response shapes (CC-4)

    @Test
    void createReturns201WithMessageAndShipment() {
        ShipmentResponse s = shipment(ShipmentStatus.PENDING, null);
        when(service.create(any())).thenReturn(s);

        ResponseEntity<Map<String, Object>> r = controller.create(new CreateShipmentRequest(7L, null, null, null, null, null));

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.getBody()).containsExactly(entry("message", "Shipment " + TN + " created"), entry("shipment", s));
    }

    @Test
    void assignReturnsMessageAndShipment() {
        ShipmentResponse s = shipment(ShipmentStatus.ASSIGNED, "delivery");
        when(service.assign(eq(5L), any())).thenReturn(s);

        assertThat(controller.assign(5L, new AssignShipmentRequest("delivery", "DHL")))
                .containsExactly(entry("message", "Shipment " + TN + " assigned to delivery"), entry("shipment", s));
    }

    @Test
    void statusChangeReturnsMessageAndShipment() {
        ShipmentResponse s = shipment(ShipmentStatus.DISPATCHED, "delivery");
        when(service.updateStatus(eq(5L), any())).thenReturn(s);

        assertThat(controller.updateStatus(5L, new UpdateShipmentStatusRequest(ShipmentStatus.DISPATCHED, null, null)))
                .containsExactly(entry("message", "Shipment " + TN + " DISPATCHED"), entry("shipment", s));
    }

    @Test
    void cancelReturnsMessageAndShipment() {
        ShipmentResponse s = shipment(ShipmentStatus.CANCELLED, null);
        when(service.cancel(5L)).thenReturn(s);

        assertThat(controller.cancel(5L))
                .containsExactly(entry("message", "Shipment " + TN + " cancelled"), entry("shipment", s));
    }

    // ------------------------------------------------------------ endpoint roles (SEC-7, SEC-10)

    private static final String[] DISPATCHERS = {"ADMIN", "SERVICE", "MANAGER", "WAREHOUSE_STAFF"};
    private static final String[] NOT_DISPATCHERS = {"DELIVERY_AGENT", "CUSTOMER", "FINANCE", "SUPPLIER",
            "PROCUREMENT_OFFICER"};

    private static boolean allows(String methodName, String role) throws NoSuchMethodException {
        Method method = Arrays.stream(ShipmentController.class.getMethods())
                .filter(m -> m.getName().equals(methodName)).findFirst()
                .orElseThrow(() -> new NoSuchMethodException(methodName));
        String expression = method.getAnnotation(PreAuthorize.class).value();
        var handler = new DefaultMethodSecurityExpressionHandler();
        var auth = new UsernamePasswordAuthenticationToken("user", "token",
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        var context = handler.createEvaluationContext(auth, new SimpleMethodInvocation(new Object(), method));
        return ExpressionUtils.evaluateAsBoolean(handler.getExpressionParser().parseExpression(expression), context);
    }

    @Test
    void onlyDispatchersCreateAssignAndCancel() throws Exception {
        for (String endpoint : List.of("create", "assign", "cancel")) {
            for (String role : DISPATCHERS) {
                assertThat(allows(endpoint, role)).as("%s by %s", endpoint, role).isTrue();
            }
            for (String role : NOT_DISPATCHERS) {
                assertThat(allows(endpoint, role)).as("%s by %s", endpoint, role).isFalse();
            }
        }
    }

    @Test
    void deliveryAgentsStillUpdateStatus() throws Exception {
        assertThat(allows("updateStatus", "DELIVERY_AGENT")).isTrue();
        assertThat(allows("updateStatus", "WAREHOUSE_STAFF")).isTrue();
        assertThat(allows("updateStatus", "CUSTOMER")).isFalse();
    }

    @Test
    void trackingIsLimitedToTheRolesThatMayViewShipments() throws Exception {
        for (String role : List.of("ADMIN", "SERVICE", "MANAGER", "WAREHOUSE_STAFF", "DELIVERY_AGENT", "CUSTOMER")) {
            assertThat(allows("track", role)).as("track by %s", role).isTrue();
            assertThat(allows("get", role)).as("get by %s", role).isTrue();
        }
        for (String role : List.of("FINANCE", "SUPPLIER", "PROCUREMENT_OFFICER")) {
            assertThat(allows("track", role)).as("track by %s", role).isFalse();
        }
    }
}
