package com.example.shipment.dto;

import com.example.shipment.domain.ShipmentStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of PUT /shipments/{id}/status: the new status, plus an optional location and text for the tracking entry. */
public record UpdateShipmentStatusRequest(
        @NotNull(message = "status is required") ShipmentStatus status,
        @Size(max = 255) String location,
        @Size(max = 500) String description) {
}
