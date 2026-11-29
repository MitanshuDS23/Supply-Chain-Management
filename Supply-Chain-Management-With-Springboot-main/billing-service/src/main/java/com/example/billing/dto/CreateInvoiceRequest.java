package com.example.billing.dto;

import com.example.billing.domain.InvoiceType;
import com.example.common.validation.ValidDate;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Body of POST /invoices. type, partyId and subtotal are required. Without a taxRate the configured tax rate
 * is used; without a dueDate the invoice is due after the configured payment terms.
 */
public record CreateInvoiceRequest(
        @NotNull(message = "type is required") InvoiceType type,
        @NotBlank(message = "partyId is required") @Size(max = 100) String partyId,
        @NotNull(message = "subtotal is required")
        @DecimalMin(value = "0", inclusive = false, message = "subtotal must be greater than 0")
        @DecimalMax(value = "9999999999999", message = "subtotal is too large") BigDecimal subtotal,
        @Positive Long orderId,
        @Positive Long purchaseOrderId,
        @DecimalMin(value = "0", message = "taxRate must be between 0 and 1")
        @DecimalMax(value = "1", message = "taxRate must be between 0 and 1")
        @Digits(integer = 1, fraction = 4, message = "taxRate allows at most 4 decimals") BigDecimal taxRate,
        @ValidDate LocalDate dueDate,
        @Size(max = 1000) String notes) {
}
