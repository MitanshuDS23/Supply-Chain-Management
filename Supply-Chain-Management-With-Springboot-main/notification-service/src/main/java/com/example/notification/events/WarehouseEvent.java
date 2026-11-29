package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * A warehouse-events record. Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WarehouseEvent(
        String eventType,
        String warehouseId,
        String warehouseCode,
        String transferId,
        String productId,
        String quantity,
        String message,
        JsonNode timestamp) implements PlatformEvent {
}
