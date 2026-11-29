package com.example.springapp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** PUT /inventory/adjust/{productId}: set the stock to a counted value. */
public record AdjustStockRequest(
        @NotNull @PositiveOrZero Integer newStock,
        @NotBlank @Size(max = 500) String reason) {
}
