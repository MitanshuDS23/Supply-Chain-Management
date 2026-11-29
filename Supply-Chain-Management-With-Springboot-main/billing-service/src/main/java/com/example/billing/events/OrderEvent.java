package com.example.billing.events;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * An event of topic {@code order-events} as billing reads it: only the fields billing needs, every other
 * field of the JSON is ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEvent(String eventType, Long orderId, @JsonAlias("customerid") String customerId, String status,
        BigDecimal totalAmount) {

    /**
     * What happened, in upper case: the eventType, or the status when the sender gave no eventType.
     * Never null ("" when both are missing).
     */
    public String type() {
        String name = status;
        if (eventType != null && !eventType.isBlank()) {
            name = eventType;
        }
        if (name == null) {
            return "";
        }
        return name.trim().toUpperCase(Locale.ROOT);
    }
}
