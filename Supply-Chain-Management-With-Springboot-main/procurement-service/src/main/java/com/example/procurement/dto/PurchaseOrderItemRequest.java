package com.example.procurement.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;

/** One requested PO line. {@code unitCost} defaults to the product's catalog price. */
public record PurchaseOrderItemRequest(
        @NotNull(message = "productId is required") @Positive Long productId,
        @NotNull(message = "quantity is required") @Positive(message = "quantity must be greater than 0")
        @Max(value = 1_000_000, message = "quantity must not exceed 1000000") Integer quantity,
        @PositiveOrZero(message = "unitCost must not be negative")
        @Digits(integer = 11, fraction = 2, message = "unitCost must have at most 2 decimal places") BigDecimal unitCost) {
}
