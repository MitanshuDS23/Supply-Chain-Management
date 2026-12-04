package com.example.springapp.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Body of POST /products. quantity is the starting stock (default 0). reorderLevel and maxCapacity are not
 * stored on the product; inventory-service gets them for the stock record.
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
