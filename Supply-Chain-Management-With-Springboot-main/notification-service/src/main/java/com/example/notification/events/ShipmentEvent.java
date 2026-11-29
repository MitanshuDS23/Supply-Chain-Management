package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * A shipment-events record (eventType is the new status, CREATED on creation). Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShipmentEvent(
        String eventType,
        String shipmentId,
        String trackingNumber,
        String orderId,
        String customerId,
        String status,
        String deliveryAgentId,
        JsonNode timestamp) implements PlatformEvent {
}
