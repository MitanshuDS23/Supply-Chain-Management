package com.example.billing.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * An event of topic {@code procurement-events} as billing reads it: only the fields billing needs, every other
 * field of the JSON is ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProcurementEvent(String eventType, Long purchaseOrderId, String poNumber, String supplierId,
        String status, BigDecimal totalAmount) {

    /**
     * What happened, in upper case: the eventType, or "PO_" + status when the sender gave only the status.
     * Never null ("" when both are missing).
     */
    public String type() {
        if (eventType != null && !eventType.isBlank()) {
            return eventType.trim().toUpperCase(Locale.ROOT);
        }
        if (status == null) {
            return "";
        }
        return "PO_" + status.trim().toUpperCase(Locale.ROOT);
    }
}
