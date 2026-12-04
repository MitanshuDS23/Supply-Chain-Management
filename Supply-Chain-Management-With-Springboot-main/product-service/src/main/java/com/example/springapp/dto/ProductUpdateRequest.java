package com.example.springapp.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Body of PUT /products/{id}. Only the fields that are sent are changed; an empty category, description,
 * barcode or supplierId removes the value. quantity cannot be changed (stock belongs to inventory-service):
 * the field only exists so that sending it gets a 400 instead of being silently ignored.
 */
public record ProductUpdateRequest(
        // null = keep the old name, so not @NotBlank. A name that is sent needs a character that is not white
        // space ("(?s)" lets "." match line breaks too).
        @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") @Size(max = 255) String name,
        @Positive @Digits(integer = 10, fraction = 2) BigDecimal price,
        @Size(max = 100) String category,
        @Size(max = 500) String description,
        @Size(max = 64) String barcode,
        @Size(max = 50) String supplierId,
        Integer quantity) {
}
