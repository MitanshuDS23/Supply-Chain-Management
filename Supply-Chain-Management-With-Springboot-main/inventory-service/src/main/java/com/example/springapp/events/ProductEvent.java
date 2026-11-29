package com.example.springapp.events;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** Consumed from {@code product-events} (produced by product-service). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductEvent(
        EventType eventType,
        Long productId,
        String name,
        String category,
        BigDecimal price,
        String supplierId,
        /* initial stock settings: only present on CREATED */
        Integer initialStock,
        Integer reorderLevel,
        Integer maxCapacity,
        String timestamp) {

    public enum EventType {
        CREATED,
        UPDATED,
        DELETED,
        /** Any type this service does not know; ignored. */
        UNKNOWN;

        @JsonCreator
        public static EventType fromJson(String value) {
            for (EventType type : values()) {
                if (type.name().equalsIgnoreCase(value)) {
                    return type;
                }
            }
            return UNKNOWN;
        }
    }
}
