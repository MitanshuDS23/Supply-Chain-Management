package com.example.procurement.dto;

import com.example.common.validation.ValidDate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * Body of POST /purchase-orders. {@code supplierId} must follow product-service's rules for a supplier id
 * ({@link SupplierIdFormat}).
 */
public record CreatePurchaseOrderRequest(
        @NotBlank(message = "supplierId is required")
        @Size(max = SupplierIdFormat.MAX_LENGTH, message = SupplierIdFormat.MAX_LENGTH_MESSAGE)
        @Pattern(regexp = SupplierIdFormat.REGEXP, message = SupplierIdFormat.MESSAGE) String supplierId,
        @FutureOrPresent(message = "expectedDeliveryDate must not be in the past")
        @ValidDate(message = "expectedDeliveryDate must be a date between the years {minYear} and {maxYear}")
        LocalDate expectedDeliveryDate,
        @Size(max = 1000) String notes,
        @NotEmpty(message = "at least one item is required") @Size(max = 200)
        List<@Valid @NotNull PurchaseOrderItemRequest> items) {
}
