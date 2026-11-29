package com.example.springapp.client;

/**
 * Body of inventory-service PUT /inventory/reduce|release/{productId}. {@code operationId} names this stock
 * change: inventory-service applies the same id only once, and POST /inventory/operations/void can undo it
 * (or stop it from ever being applied), whatever happened to the original call.
 */
public record StockChangeRequest(int quantity, String performedBy, String notes, String operationId) {
}
