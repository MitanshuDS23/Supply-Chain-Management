package com.example.warehouse.dto;

import com.example.warehouse.domain.WarehouseStock;

public record StockResponse(Long id, Long warehouseId, Long productId, String productName, String binLocation,
        int quantity) {

    public static StockResponse from(WarehouseStock s) {
        return new StockResponse(s.getId(), s.getWarehouseId(), s.getProductId(), s.getProductName(),
                s.getBinLocation(), s.getQuantity());
    }
}
