package com.example.billing.dto;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** An invoice as it is returned in JSON (see docs/ARCHITECTURE.md). */
public record InvoiceResponse(Long id, String invoiceNumber, InvoiceType type, Long orderId, Long purchaseOrderId,
        String partyId, InvoiceStatus status, BigDecimal subtotal, BigDecimal taxRate, BigDecimal taxAmount,
        BigDecimal totalAmount, BigDecimal amountPaid, BigDecimal balanceDue, LocalDate issueDate, LocalDate dueDate,
        String notes, LocalDateTime createdAt) {

    public static InvoiceResponse from(Invoice invoice) {
        // The tax rate is stored with 4 decimals (0.1800) and returned without the zeros at the end (0.18).
        BigDecimal taxRate = invoice.getTaxRate();
        if (taxRate != null) {
            taxRate = taxRate.stripTrailingZeros();
        }
        return new InvoiceResponse(invoice.getId(), invoice.getInvoiceNumber(), invoice.getType(),
                invoice.getOrderId(), invoice.getPurchaseOrderId(), invoice.getPartyId(), invoice.getStatus(),
                invoice.getSubtotal(), taxRate, invoice.getTaxAmount(), invoice.getTotalAmount(),
                invoice.getAmountPaid(), invoice.getBalanceDue(), invoice.getIssueDate(), invoice.getDueDate(),
                invoice.getNotes(), invoice.getCreatedAt());
    }
}
