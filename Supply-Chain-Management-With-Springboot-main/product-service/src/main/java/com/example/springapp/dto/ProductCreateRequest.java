package com.example.springapp.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * POST /products. {@code quantity} is the initial stock (default 0); {@code reorderLevel} and
 * {@code maxCapacity} only configure the inventory record created for the product.
 */
public record ProductCreateRequest(
        @NotBlank @Size(max = 255) String name,
        @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal price,
        @Size(max = 100) String category,
        @Size(max = 500) String description,
        @Size(max = 64) String barcode,
        @Size(max = 50) String supplierId,
        @PositiveOrZero Integer quantity,
        @PositiveOrZero Integer reorderLevel,
        @Positive Integer maxCapacity) {
}
