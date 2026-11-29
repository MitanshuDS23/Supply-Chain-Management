package com.example.warehouse.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreateTransferRequest(
        @NotNull(message = "sourceWarehouseId is required") Long sourceWarehouseId,
        @NotNull(message = "destinationWarehouseId is required") Long destinationWarehouseId,
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @Positive(message = "quantity must be greater than 0")
        @Max(1_000_000) Integer quantity,
        @Size(max = 1000) String notes) {
}
