package com.example.shipment.events;

import com.example.shipment.domain.Shipment;

import java.time.Instant;

/**
 * Payload of topic {@code shipment-events}. {@code eventType} is the new status of the shipment, or CREATED for
 * a new shipment.
 */
public record ShipmentEvent(String eventType, Long shipmentId, String trackingNumber, Long orderId,
        String customerId, String status, String deliveryAgentId, Instant timestamp) {

    /** Copies the shipment as it is right now. */
    public static ShipmentEvent of(String eventType, Shipment shipment, Instant timestamp) {
        return new ShipmentEvent(eventType, shipment.getId(), shipment.getTrackingNumber(), shipment.getOrderId(),
                shipment.getCustomerId(), shipment.getStatus().name(), shipment.getDeliveryAgentId(), timestamp);
    }
}
