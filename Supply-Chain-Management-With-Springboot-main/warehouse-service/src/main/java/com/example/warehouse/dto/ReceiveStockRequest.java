package com.example.warehouse.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record ReceiveStockRequest(
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @Positive(message = "quantity must be greater than 0")
        @Max(1_000_000) Integer quantity,
        @Size(max = 64) String binLocation) {
}
