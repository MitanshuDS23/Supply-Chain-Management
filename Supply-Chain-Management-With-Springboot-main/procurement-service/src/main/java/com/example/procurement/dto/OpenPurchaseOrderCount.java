package com.example.procurement.dto;

/**
 * Internal GET /purchase-orders/open-count: how many open purchase orders (not RECEIVED or CANCELLED) contain
 * the product. product-service refuses to delete a product while this is above 0.
 */
public record OpenPurchaseOrderCount(Long productId, long openPurchaseOrders) {
}
