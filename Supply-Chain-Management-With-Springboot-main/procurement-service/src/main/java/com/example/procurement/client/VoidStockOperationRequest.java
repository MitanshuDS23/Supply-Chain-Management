package com.example.procurement.client;

/** Body of inventory-service POST /inventory/operations/void. */
public record VoidStockOperationRequest(String operationId, Long productId) {
}
