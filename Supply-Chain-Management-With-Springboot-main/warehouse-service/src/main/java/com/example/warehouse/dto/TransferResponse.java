package com.example.warehouse.dto;

import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.TransferStatus;

import java.time.Instant;

public record TransferResponse(Long id, String transferNumber, Long sourceWarehouseId, Long destinationWarehouseId,
        Long productId, String productName, int quantity, TransferStatus status, String requestedBy, String notes,
        Instant createdAt, Instant dispatchedAt, Instant completedAt) {

    public static TransferResponse from(StockTransfer t) {
        return new TransferResponse(t.getId(), t.getTransferNumber(), t.getSourceWarehouseId(),
                t.getDestinationWarehouseId(), t.getProductId(), t.getProductName(), t.getQuantity(), t.getStatus(),
                t.getRequestedBy(), t.getNotes(), t.getCreatedAt(), t.getDispatchedAt(), t.getCompletedAt());
    }
}
