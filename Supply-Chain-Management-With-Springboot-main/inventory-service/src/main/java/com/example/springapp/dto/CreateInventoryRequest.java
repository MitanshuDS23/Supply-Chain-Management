package com.example.springapp.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** POST /inventory: a new, empty stock record for an existing product. */
public record CreateInventoryRequest(
        @NotNull @Positive Long productId,
        @NotNull @PositiveOrZero Integer reorderLevel,
        @NotNull @Positive Integer maxCapacity,
        @Size(max = 255) String location) {
}
