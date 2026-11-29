package com.example.shipment.events;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * An event from topic {@code order-events}, as far as shipment-service needs it. Only these fields are read;
 * everything else in the JSON (items, timestamp in whatever format) is ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEvent(String eventType, Long orderId, @JsonAlias("customerid") String customerId, String status,
        BigDecimal totalAmount, String shippingAddress) {

    /**
     * What happened to the order, in upper case: {@code eventType}, or {@code status} for a producer that sends
     * only the status. "" when both are missing.
     */
    public String type() {
        boolean eventTypeGiven = eventType != null && !eventType.isBlank();
        String rawType = eventTypeGiven ? eventType : status;
        if (rawType == null) {
            return "";
        }
        return rawType.trim().toUpperCase(Locale.ROOT);
    }
}
