package com.example.springapp.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/** Consumed from {@code order-events} (produced by order-service), logged only. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEvent(
        String eventType,
        Long orderId,
        String customerId,
        String status,
        BigDecimal totalAmount,
        String shippingAddress,
        List<Item> items,
        String timestamp) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(Long productId, String productName, Integer quantity, BigDecimal unitPrice) {
    }

    public int itemCount() {
        return items == null ? 0 : items.size();
    }
}
