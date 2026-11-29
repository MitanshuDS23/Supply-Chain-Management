package com.example.springapp.events;

import com.example.springapp.models.OrderStatus;
import com.example.springapp.models.Orders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Payload of topic {@code order-events} (see docs/ARCHITECTURE.md section 4):
 * {eventType, orderId, customerId, status, totalAmount, shippingAddress,
 *  items:[{productId, productName, quantity, unitPrice}], timestamp}.
 */
public record OrderEvent(OrderEventType eventType, Long orderId, String customerId, OrderStatus status,
        BigDecimal totalAmount, String shippingAddress, List<Item> items, Instant timestamp) {

    /** What happened to the order. */
    public enum OrderEventType {
        CREATED, CONFIRMED, SHIPPED, DELIVERED, CANCELLED
    }

    /** One order line inside the event. */
    public record Item(Long productId, String productName, Integer quantity, BigDecimal unitPrice) {
    }

    /** Copies the order as it is right now. Call it inside the transaction, while the items can still be loaded. */
    public static OrderEvent of(OrderEventType type, Orders order) {
        List<Item> items = order.getItems().stream()
                .map(item -> new Item(item.getProductId(), item.getProductName(), item.getQuantity(),
                        item.getUnitPrice()))
                .toList();
        return new OrderEvent(type, order.getId(), order.getCustomerid(), order.getStatus(), order.getTotalAmount(),
                order.getShippingAddress(), items, Instant.now());
    }
}
