package com.example.billing.events;

import com.example.billing.domain.Invoice;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The event billing-service publishes on topic {@code billing-events}. {@code amount} is the payment amount
 * for PAYMENT_RECEIVED and the invoice total for every other event type.
 */
public record BillingEvent(String eventType, Long invoiceId, String invoiceNumber, String invoiceType, Long orderId,
        Long purchaseOrderId, String partyId, BigDecimal amount, BigDecimal balanceDue, Instant timestamp) {

    public static final String INVOICE_CREATED = "INVOICE_CREATED";
    public static final String PAYMENT_RECEIVED = "PAYMENT_RECEIVED";
    public static final String INVOICE_PAID = "INVOICE_PAID";
    public static final String INVOICE_OVERDUE = "INVOICE_OVERDUE";
    public static final String INVOICE_CANCELLED = "INVOICE_CANCELLED";

    /** Builds the event from the invoice as it is right now. */
    public static BillingEvent of(String eventType, Invoice invoice, BigDecimal amount, Instant timestamp) {
        return new BillingEvent(eventType, invoice.getId(), invoice.getInvoiceNumber(), invoice.getType().name(),
                invoice.getOrderId(), invoice.getPurchaseOrderId(), invoice.getPartyId(), amount,
                invoice.getBalanceDue(), timestamp);
    }
}
