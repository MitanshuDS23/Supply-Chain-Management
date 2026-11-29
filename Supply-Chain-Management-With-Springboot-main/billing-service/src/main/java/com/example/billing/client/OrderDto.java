package com.example.billing.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;

/**
 * The fields of order-service's Order JSON that billing needs. The field is really called "customerid"
 * (lower case) in that JSON.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderDto(Long id, String customerid, String status, BigDecimal totalAmount) {

    /** CONFIRMED and the statuses that can only come after it: PLACED -> CONFIRMED -> SHIPPED -> DELIVERED. */
    private static final Set<String> CONFIRMED_OR_LATER = Set.of("CONFIRMED", "SHIPPED", "DELIVERED");

    /**
     * True when the order was confirmed: it is CONFIRMED now, or already SHIPPED or DELIVERED. A CANCELLED
     * order does not count, even if it was confirmed before it was cancelled.
     */
    public boolean isConfirmedOrLater() {
        return CONFIRMED_OR_LATER.contains(normalizedStatus());
    }

    /** True only when the status is CANCELLED: an order never leaves that status. */
    public boolean isCancelled() {
        return "CANCELLED".equals(normalizedStatus());
    }

    /** The status in upper case without spaces around it, or "" when there is none. */
    private String normalizedStatus() {
        if (status == null) {
            return "";
        }
        return status.trim().toUpperCase(Locale.ROOT);
    }
}
