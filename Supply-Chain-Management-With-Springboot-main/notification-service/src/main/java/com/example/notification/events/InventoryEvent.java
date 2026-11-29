package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * An inventory-events record (quantity = stock after the change, threshold = reorder level). Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InventoryEvent(
        String eventType,
        String productId,
        String productName,
        String quantity,
        String threshold,
        String change,
        String transactionType,
        JsonNode timestamp) implements PlatformEvent {
}
