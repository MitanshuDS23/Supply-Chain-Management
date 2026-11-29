package com.example.warehouse.events;

import java.time.Instant;

/**
 * warehouse-events payload (docs/ARCHITECTURE.md section 4). For transfer events the warehouse is the
 * source, except TRANSFER_COMPLETED which names the destination; CAPACITY_WARNING has no transfer/product.
 */
public record WarehouseEvent(WarehouseEventType eventType, Long warehouseId, String warehouseCode, Long transferId,
        Long productId, Integer quantity, String message, Instant timestamp) {
}
