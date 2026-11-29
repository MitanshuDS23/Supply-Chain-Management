package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * A product-events record. Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductEvent(
        String eventType,
        String productId,
        String name,
        String category,
        BigDecimal price,
        String supplierId,
        JsonNode timestamp) implements PlatformEvent {
}
