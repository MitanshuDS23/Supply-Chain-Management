package com.example.shipment.dto;

import com.example.shipment.domain.Shipment;
import com.example.shipment.domain.ShipmentStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** The shipment JSON that the API returns (see docs/ARCHITECTURE.md). */
public record ShipmentResponse(Long id, String trackingNumber, Long orderId, String customerId, String carrier,
        String deliveryAgentId, String originWarehouseCode, String destinationAddress, ShipmentStatus status,
        LocalDate estimatedDeliveryDate, LocalDateTime dispatchedAt, LocalDateTime deliveredAt,
        LocalDateTime createdAt, LocalDateTime updatedAt, List<TrackingEventResponse> trackingEvents) {

    /** Must be called inside a transaction, because the tracking events of a shipment are loaded lazily. */
    public static ShipmentResponse from(Shipment shipment) {
        List<TrackingEventResponse> trackingEvents = shipment.getTrackingEvents().stream()
                .map(TrackingEventResponse::from)
                .toList();
        return new ShipmentResponse(shipment.getId(), shipment.getTrackingNumber(), shipment.getOrderId(),
                shipment.getCustomerId(), shipment.getCarrier(), shipment.getDeliveryAgentId(),
                shipment.getOriginWarehouseCode(), shipment.getDestinationAddress(), shipment.getStatus(),
                shipment.getEstimatedDeliveryDate(), shipment.getDispatchedAt(), shipment.getDeliveredAt(),
                shipment.getCreatedAt(), shipment.getUpdatedAt(), trackingEvents);
    }
}
