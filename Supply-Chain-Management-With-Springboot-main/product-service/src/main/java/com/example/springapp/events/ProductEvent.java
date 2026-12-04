package com.example.springapp.events;

import com.example.springapp.models.Product;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The JSON message on the Kafka topic "product-events" (see docs/ARCHITECTURE.md, section 4). Only CREATED
 * carries the stock settings, as a fallback for a failed direct call to inventory-service.
 */
public record ProductEvent(
        EventType eventType,
        Long productId,
        String name,
        String category,
        BigDecimal price,
        String supplierId,
        Integer initialStock,
        Integer reorderLevel,
        Integer maxCapacity,
        Instant timestamp) {

    public enum EventType {
        CREATED,
        UPDATED,
        DELETED
    }

    /** UPDATED or DELETED event: the three nulls are initialStock, reorderLevel and maxCapacity. */
    public static ProductEvent of(EventType type, Product product) {
        return new ProductEvent(type, product.getId(), product.getName(), product.getCategory(),
                product.getPrice(), product.getSupplierId(), null, null, null, Instant.now());
    }

    public static ProductEvent created(Product product, int initialStock, int reorderLevel, int maxCapacity) {
        return new ProductEvent(EventType.CREATED, product.getId(), product.getName(), product.getCategory(),
                product.getPrice(), product.getSupplierId(), initialStock, reorderLevel, maxCapacity, Instant.now());
    }
}
