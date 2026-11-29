package com.example.procurement.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Answer of GET /purchase-orders/summary. {@code total} is the number of purchase orders and
 * {@code countsByStatus} has an entry for every status (0 if there is none). {@code openValue} is the value
 * that is still to be received on APPROVED, SENT and PARTIALLY_RECEIVED orders: the sum of
 * (quantity - receivedQuantity) * unitCost over their lines, with 2 decimals.
 */
public record PurchaseOrderSummary(long total, Map<String, Long> countsByStatus, BigDecimal openValue) {
}
