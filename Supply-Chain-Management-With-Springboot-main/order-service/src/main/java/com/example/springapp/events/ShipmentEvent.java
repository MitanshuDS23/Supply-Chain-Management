package com.example.springapp.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The fields of a shipment-events record the order-service reacts to (eventType == new shipment status).
 * Types are kept loose (String) so unknown statuses never break deserialization.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ShipmentEvent {
    private String eventType;
    private Long shipmentId;
    private String trackingNumber;
    private Long orderId;
    private String customerId;
    private String status;
    private String deliveryAgentId;
}
