package com.example.shipment.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Locale;

/**
 * The fields of order-service's Order JSON that shipment-service needs. {@code customerid} is in lower case
 * because order-service still uses this old field name.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderDto(Long id, String customerid, String status, String shippingAddress) {

    public static final String CONFIRMED = "CONFIRMED";
    public static final String SHIPPED = "SHIPPED";
    public static final String DELIVERED = "DELIVERED";
    public static final String CANCELLED = "CANCELLED";

    /** The status in upper case and without spaces around it; "" if order-service sent none. */
    public String normalizedStatus() {
        if (status == null) {
            return "";
        }
        return status.trim().toUpperCase(Locale.ROOT);
    }

    public boolean isConfirmed() {
        return CONFIRMED.equals(normalizedStatus());
    }

    public boolean isShipped() {
        return SHIPPED.equals(normalizedStatus());
    }

    public boolean isCancelled() {
        return CANCELLED.equals(normalizedStatus());
    }

    /** SHIPPED or DELIVERED: the order has left the warehouse (shipped for a dispatch, or transferred by hand). */
    public boolean isShippedOrDelivered() {
        String normalized = normalizedStatus();
        return SHIPPED.equals(normalized) || DELIVERED.equals(normalized);
    }
}
