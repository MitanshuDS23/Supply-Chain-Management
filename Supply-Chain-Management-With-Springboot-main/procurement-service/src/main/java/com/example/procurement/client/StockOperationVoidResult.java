package com.example.procurement.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Answer of POST /inventory/operations/void. {@code status} is VOIDED. {@code applied} is true when a stock
 * change was really undone, and false when the operation had never been applied (or was voided before).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record StockOperationVoidResult(String operationId, String status, boolean applied) {
}
