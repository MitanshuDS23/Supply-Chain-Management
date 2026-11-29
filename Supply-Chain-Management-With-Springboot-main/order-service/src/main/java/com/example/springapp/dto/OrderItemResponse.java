package com.example.springapp.dto;

import com.example.springapp.models.OrderItem;

import java.math.BigDecimal;

/** One line (product, quantity, prices) inside the order JSON. */
public record OrderItemResponse(Long id, Long orderId, Long productId, String productName, Integer quantity,
        BigDecimal unitPrice, BigDecimal totalPrice) {

    public static OrderItemResponse from(Long orderId, OrderItem item) {
        return new OrderItemResponse(item.getId(), orderId, item.getProductId(), item.getProductName(),
                item.getQuantity(), item.getUnitPrice(), item.getTotalPrice());
    }
}
