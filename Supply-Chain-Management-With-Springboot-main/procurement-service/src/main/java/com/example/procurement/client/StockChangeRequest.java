package com.example.procurement.client;

/**
 * Body of inventory-service PUT /inventory/restock/{productId}. {@code operationId} names this stock change:
 * inventory-service applies the same id only once, and POST /inventory/operations/void can undo it (or, if it
 * has not arrived yet, make sure it is refused when it does).
 */
public record StockChangeRequest(int quantity, String performedBy, String notes, String operationId) {
}
