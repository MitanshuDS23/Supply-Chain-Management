package com.example.shipment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of PUT /shipments/{id}/assign: the delivery agent (a username) and, optionally, the carrier. */
public record AssignShipmentRequest(
        @NotBlank(message = "deliveryAgentId is required") @Size(max = 100) String deliveryAgentId,
        @Size(max = 100) String carrier) {
}
