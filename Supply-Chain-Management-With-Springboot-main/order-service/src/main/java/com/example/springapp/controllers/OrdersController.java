package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.common.security.Roles;
import com.example.springapp.dto.CreateOrderRequest;
import com.example.springapp.dto.OrderResponse;
import com.example.springapp.models.OrderStatus;
import com.example.springapp.service.OrdersService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST endpoints for orders (reached through the gateway as /api/orders). {@code @PreAuthorize} decides which
 * roles may call an endpoint; which orders a caller may see or change is checked in {@link OrdersService}.
 */
@RestController
@RequestMapping("/orders")
@Validated
@RequiredArgsConstructor
public class OrdersController {

    /** Staff read every order, customers only their own (checked in the service). */
    static final String READ = Authz.STAFF + " or hasRole('" + Roles.CUSTOMER + "')";
    /** ORDER_MANAGE roles, or the customer who owns the order while it is still PLACED (checked in the service). */
    static final String CANCEL = Authz.ORDER_MANAGE + " or hasRole('" + Roles.CUSTOMER + "')";

    private final OrdersService ordersService;

    @PostMapping
    @PreAuthorize(Authz.ORDER_CREATE)
    public ResponseEntity<Map<String, Object>> placeOrder(@Valid @RequestBody CreateOrderRequest request) {
        OrderResponse order = ordersService.placeOrder(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(body("Order placed with order id " + order.id(), order));
    }

    @GetMapping
    @PreAuthorize(READ)
    public Page<OrderResponse> getOrders(
            @RequestParam(defaultValue = "0") @Min(value = 0, message = "pageNo must be >= 0") int pageNo,
            @RequestParam(defaultValue = "50") @Min(value = 1, message = "pageSize must be >= 1")
            @Max(value = 500, message = "pageSize must be <= 500") int pageSize) {
        return ordersService.getOrders(pageNo, pageSize);
    }

    @GetMapping("/my")
    @PreAuthorize(READ)
    public List<OrderResponse> getMyOrders() {
        return ordersService.getMyOrders();
    }

    @GetMapping("/status/{status}")
    @PreAuthorize(READ)
    public List<OrderResponse> getOrdersByStatus(@PathVariable String status) {
        return ordersService.getOrdersByStatus(status);
    }

    @GetMapping("/{id}")
    @PreAuthorize(READ)
    public OrderResponse getOrderById(@PathVariable Long id) {
        return ordersService.getOrder(id);
    }

    @PutMapping("/{id}/accept")
    @PreAuthorize(Authz.ORDER_MANAGE)
    public Map<String, Object> acceptOrder(@PathVariable Long id) {
        return body("Order " + id + " confirmed", ordersService.acceptOrder(id));
    }

    @PutMapping("/{id}/transfer/{deliveryAgentId}")
    @PreAuthorize(Authz.ORDER_MANAGE)
    public Map<String, Object> transferOrder(@PathVariable Long id, @PathVariable String deliveryAgentId) {
        OrderResponse order = ordersService.transferOrder(id, deliveryAgentId);
        return body("Order " + id + " shipped with delivery agent " + order.deliveryboyid(), order);
    }

    /**
     * Internal "ship gate": shipment-service calls it (with a SERVICE token) just before it dispatches a
     * shipment. A CONFIRMED order becomes SHIPPED; an order that is already SHIPPED or DELIVERED is returned
     * unchanged; any other status is a 409. {@code deliveryAgentId} is optional.
     */
    @PutMapping("/{id}/ship")
    @PreAuthorize(Authz.INTERNAL)
    public Map<String, Object> shipOrder(@PathVariable Long id,
            @RequestParam(required = false) String deliveryAgentId) {
        OrderResponse order = ordersService.shipOrder(id, deliveryAgentId);
        String message;
        if (order.status() == OrderStatus.SHIPPED) {
            message = "Order " + id + " shipped";
        } else {
            message = "Order " + id + " is already " + order.status();
        }
        return body(message, order);
    }

    @PutMapping("/{id}/deliver")
    @PreAuthorize(Authz.DELIVERY)
    public Map<String, Object> deliverOrder(@PathVariable Long id) {
        return body("Order " + id + " delivered", ordersService.deliverOrder(id));
    }

    @PutMapping("/{id}/cancel")
    @PreAuthorize(CANCEL)
    public Map<String, Object> cancelOrder(@PathVariable Long id) {
        return body("Order " + id + " cancelled", ordersService.cancelOrder(id));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.ADMIN)
    public Map<String, Object> deleteOrder(@PathVariable Long id) {
        return Map.of("message", ordersService.deleteOrder(id));
    }

    /** The {@code {message, order}} JSON that the endpoints which change an order answer with. */
    private static Map<String, Object> body(String message, OrderResponse order) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("order", order);
        return body;
    }
}
