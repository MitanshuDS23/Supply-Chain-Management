package com.example.warehouse.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record PickStockRequest(
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @Positive(message = "quantity must be greater than 0")
        @Max(1_000_000) Integer quantity) {
}
