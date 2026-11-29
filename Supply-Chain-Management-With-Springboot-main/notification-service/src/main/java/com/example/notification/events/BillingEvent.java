package com.example.notification.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * A billing-events record (amount = payment amount for PAYMENT_RECEIVED, invoice total otherwise). Lenient on purpose: ids and quantities are read as text,
 * unknown fields are ignored and the timestamp is accepted in any JSON shape.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BillingEvent(
        String eventType,
        String invoiceId,
        String invoiceNumber,
        String invoiceType,
        String orderId,
        String purchaseOrderId,
        String partyId,
        BigDecimal amount,
        BigDecimal balanceDue,
        JsonNode timestamp) implements PlatformEvent {
}
