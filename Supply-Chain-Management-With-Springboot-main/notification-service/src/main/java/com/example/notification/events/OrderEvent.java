package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * An order-events record. Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEvent(
        String eventType,
        String orderId,
        @JsonAlias("customerid") String customerId,
        String status,
        BigDecimal totalAmount,
        String shippingAddress,
        JsonNode timestamp) implements PlatformEvent {
}
