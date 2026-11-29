package com.example.procurement.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** One line of a receipt: how many units of a product arrived. */
public record ReceiveItemRequest(
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @Positive(message = "quantity must be greater than 0")
        @Max(value = 1_000_000, message = "quantity must not exceed 1000000") Integer quantity) {
}
