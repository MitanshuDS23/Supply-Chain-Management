package com.example.procurement.dto;

import com.example.common.validation.ValidDate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * Body of PUT /purchase-orders/{id}: changes a DRAFT purchase order. A field that is null is left as it is;
 * {@code items} replaces all lines. {@code supplierId} must follow product-service's rules for a supplier id
 * ({@link SupplierIdFormat}).
 */
public record UpdatePurchaseOrderRequest(
        @Size(max = SupplierIdFormat.MAX_LENGTH, message = SupplierIdFormat.MAX_LENGTH_MESSAGE)
        @Pattern(regexp = "(?s).*\\S.*", message = "supplierId must not be blank")
        @Pattern(regexp = SupplierIdFormat.REGEXP, message = SupplierIdFormat.MESSAGE) String supplierId,
        @FutureOrPresent(message = "expectedDeliveryDate must not be in the past")
        @ValidDate(message = "expectedDeliveryDate must be a date between the years {minYear} and {maxYear}")
        LocalDate expectedDeliveryDate,
        @Size(max = 1000) String notes,
        @Size(min = 1, max = 200, message = "items must contain between 1 and 200 lines")
        List<@Valid @NotNull PurchaseOrderItemRequest> items) {
}
