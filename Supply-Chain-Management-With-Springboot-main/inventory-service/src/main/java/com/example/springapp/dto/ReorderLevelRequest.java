package com.example.springapp.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/** PUT /inventory/reorder-level/{productId}: the stock level at or below which the product counts as low. */
public record ReorderLevelRequest(@NotNull @PositiveOrZero Integer reorderLevel) {
}
