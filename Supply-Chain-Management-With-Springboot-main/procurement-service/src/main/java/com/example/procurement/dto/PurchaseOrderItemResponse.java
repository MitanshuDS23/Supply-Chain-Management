package com.example.procurement.dto;

import com.example.procurement.domain.PurchaseOrderItem;

import java.math.BigDecimal;

/** One line (product, quantities, cost) inside the purchase order JSON. */
public record PurchaseOrderItemResponse(Long id, Long productId, String productName, int quantity,
        int receivedQuantity, BigDecimal unitCost, BigDecimal lineTotal) {

    public static PurchaseOrderItemResponse from(PurchaseOrderItem item) {
        return new PurchaseOrderItemResponse(item.getId(), item.getProductId(), item.getProductName(),
                item.getQuantity(), item.getReceivedQuantity(), item.getUnitCost(), item.getLineTotal());
    }
}
