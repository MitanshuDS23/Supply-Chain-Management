package com.example.billing.dto;

import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentMethod;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A payment as it is returned in JSON. */
public record PaymentResponse(Long id, Long invoiceId, BigDecimal amount, PaymentMethod method, String reference,
        LocalDateTime paidAt, String recordedBy) {

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getInvoice().getId(), payment.getAmount(),
                payment.getMethod(), payment.getReference(), payment.getPaidAt(), payment.getRecordedBy());
    }
}
