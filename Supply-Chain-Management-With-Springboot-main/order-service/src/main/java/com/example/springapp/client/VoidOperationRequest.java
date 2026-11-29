package com.example.springapp.client;

/** Body of inventory-service POST /inventory/operations/void. */
public record VoidOperationRequest(String operationId, Long productId) {
}
