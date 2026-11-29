package com.example.warehouse.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Sets the absolute quantity of a product in the warehouse (stock count correction). */
public record AdjustStockRequest(
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @PositiveOrZero(message = "quantity must be >= 0")
        @Max(10_000_000) Integer quantity,
        @NotBlank(message = "reason is required") @Size(max = 500) String reason) {
}
