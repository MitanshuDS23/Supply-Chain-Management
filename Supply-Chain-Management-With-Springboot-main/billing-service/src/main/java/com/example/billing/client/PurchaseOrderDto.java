package com.example.billing.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** The fields of procurement-service's PurchaseOrder JSON that billing needs. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PurchaseOrderDto(Long id, String poNumber, String supplierId, String status, BigDecimal totalAmount) {

    /**
     * True when every line of the purchase order was received. RECEIVED is where a purchase order ends
     * (DRAFT -> PENDING_APPROVAL -> APPROVED -> SENT -> PARTIALLY_RECEIVED -> RECEIVED; it can be CANCELLED
     * only before anything was received), so no other status means that the goods have arrived.
     */
    public boolean isReceived() {
        return status != null && "RECEIVED".equalsIgnoreCase(status.trim());
    }
}
