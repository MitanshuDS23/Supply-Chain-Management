package com.example.shipment.dto;

import com.example.common.validation.ValidDate;
import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * Body of POST /shipments: a shipment created by hand for an order that is CONFIRMED, or SHIPPED without an
 * active shipment. customerId and destinationAddress are optional: both are always taken from the order, and a
 * value that is not the same as the order's is rejected with 400.
 */
public record CreateShipmentRequest(
        @NotNull(message = "orderId is required") @Positive(message = "orderId must be positive") Long orderId,
        @Size(max = 100) String customerId,
        @Size(max = 100) String carrier,
        @Size(max = 50) String originWarehouseCode,
        @Size(max = 500) String destinationAddress,
        @FutureOrPresent(message = "estimatedDeliveryDate cannot be in the past") @ValidDate
        LocalDate estimatedDeliveryDate) {
}
