package com.example.springapp.events;

import com.example.springapp.models.Inventory;
import com.example.springapp.models.TransactionType;

import java.time.Instant;

/**
 * Payload of topic {@code inventory-events}: {@code quantity} is the stock after the change,
 * {@code threshold} the reorder level, {@code change} the signed stock delta.
 */
public record InventoryEvent(
        EventType eventType,
        Long productId,
        String productName,
        Integer quantity,
        Integer threshold,
        Integer change,
        TransactionType transactionType,
        Instant timestamp) {

    public enum EventType {
        STOCK_UPDATED,
        LOW_STOCK_ALERT,
        OUT_OF_STOCK
    }

    public static InventoryEvent of(EventType type, Inventory inventory, int change, TransactionType transactionType) {
        return new InventoryEvent(type, inventory.getProductId(), inventory.getProductName(),
                inventory.getCurrentStock(), inventory.getReorderLevel(), change, transactionType, Instant.now());
    }
}
