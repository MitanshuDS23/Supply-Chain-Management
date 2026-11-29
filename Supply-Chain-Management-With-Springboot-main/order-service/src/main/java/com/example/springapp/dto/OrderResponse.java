package com.example.springapp.dto;

import com.example.springapp.models.OrderStatus;
import com.example.springapp.models.Orders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The order JSON that the API returns. The old lower-case field names (customerid, producerid, deliveryboyid)
 * are kept because the frontend uses them.
 */
public record OrderResponse(Long id, String customerid, String producerid, String deliveryboyid, OrderStatus status,
        Instant orderDate, BigDecimal totalAmount, String shippingAddress, String notes,
        List<OrderItemResponse> items) {

    /** Must be called inside a transaction, because the items of an order are loaded lazily. */
    public static OrderResponse from(Orders order) {
        List<OrderItemResponse> items = order.getItems().stream()
                .map(item -> OrderItemResponse.from(order.getId(), item))
                .toList();
        return new OrderResponse(order.getId(), order.getCustomerid(), order.getProducerid(),
                order.getDeliveryboyid(), order.getStatus(), order.getOrderDate(), order.getTotalAmount(),
                order.getShippingAddress(), order.getNotes(), items);
    }
}
