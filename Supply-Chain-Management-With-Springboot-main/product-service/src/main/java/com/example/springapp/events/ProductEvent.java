package com.example.springapp.events;

import com.example.springapp.models.Product;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Payload of topic {@code product-events} (see docs/ARCHITECTURE.md section 4). The stock settings
 * (initialStock, reorderLevel, maxCapacity) are only set on CREATED so inventory-service can create an
 * accurate record if the direct call to it failed; they are null on UPDATED/DELETED.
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

    public static ProductEvent of(EventType type, Product product) {
        return new ProductEvent(type, product.getId(), product.getName(), product.getCategory(),
                product.getPrice(), product.getSupplierId(), null, null, null, Instant.now());
    }

    public static ProductEvent created(Product product, int initialStock, int reorderLevel, int maxCapacity) {
        return new ProductEvent(EventType.CREATED, product.getId(), product.getName(), product.getCategory(),
                product.getPrice(), product.getSupplierId(), initialStock, reorderLevel, maxCapacity, Instant.now());
    }
}
