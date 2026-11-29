package com.example.billing.dto;

import com.example.billing.domain.PaymentMethod;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** Body of POST /invoices/{id}/payments. */
public record RecordPaymentRequest(
        @NotNull(message = "amount is required")
        @DecimalMin(value = "0", inclusive = false, message = "amount must be greater than 0")
        @DecimalMax(value = "9999999999999", message = "amount is too large") BigDecimal amount,
        @NotNull(message = "method is required") PaymentMethod method,
        @Size(max = 100) String reference) {
}
