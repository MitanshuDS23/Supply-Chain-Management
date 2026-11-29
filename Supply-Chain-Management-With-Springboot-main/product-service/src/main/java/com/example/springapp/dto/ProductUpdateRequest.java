package com.example.springapp.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * PUT /products/{id}: partial update, a {@code null} field is left untouched. For the optional
 * text fields (category, description, barcode, supplierId) an empty string clears the value.
 *
 * <p>{@code quantity} cannot be updated: stock is owned by inventory-service and changed through the
 * /inventory endpoints. The component only exists so that a request that still sends a non-null quantity
 * gets a 400 ("quantity is managed by inventory-service (use /inventory endpoints)") instead of having the
 * value silently ignored.</p>
 */
public record ProductUpdateRequest(
        @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") @Size(max = 255) String name,
        @Positive @Digits(integer = 10, fraction = 2) BigDecimal price,
        @Size(max = 100) String category,
        @Size(max = 500) String description,
        @Size(max = 64) String barcode,
        @Size(max = 50) String supplierId,
        Integer quantity) {
}
