package com.example.warehouse.service;

import com.example.common.security.SecurityUtils;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.domain.WarehouseStock;
import com.example.warehouse.dto.AdjustStockRequest;
import com.example.warehouse.dto.PickStockRequest;
import com.example.warehouse.dto.ReceiveStockRequest;
import com.example.warehouse.dto.StockResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Direct stock operations on one warehouse: receive, pick, adjust. */
@Service
@Slf4j
@RequiredArgsConstructor
public class StockService {

    private final StockLedger ledger;
    private final CatalogService catalog;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockResponse receive(Long warehouseId, ReceiveStockRequest request) {
        ledger.requireExists(warehouseId);
        String productName = productName(warehouseId, request.productId());
        Warehouse warehouse = ledger.lockWarehouse(warehouseId);
        StockLedger.Added added = ledger.add(warehouse, request.productId(), productName, request.quantity(),
                request.binLocation());
        log.info("Received {} x product {} into {} by {} (now {})", request.quantity(), request.productId(),
                warehouse.getCode(), SecurityUtils.currentUsername(), added.stock().getQuantity());
        ledger.warnIfNearCapacity(warehouse, added.usedAfter());
        return StockResponse.from(added.stock());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockResponse pick(Long warehouseId, PickStockRequest request) {
        ledger.requireExists(warehouseId);
        WarehouseStock row = ledger.remove(warehouseId, request.productId(), request.quantity());
        log.info("Picked {} x product {} from warehouse {} by {} (now {})", request.quantity(), request.productId(),
                warehouseId, SecurityUtils.currentUsername(), row.getQuantity());
        return StockResponse.from(row);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockResponse adjust(Long warehouseId, AdjustStockRequest request) {
        ledger.requireExists(warehouseId);
        String productName = productName(warehouseId, request.productId());
        Warehouse warehouse = ledger.lockWarehouse(warehouseId);
        WarehouseStock row = ledger.setQuantity(warehouse, request.productId(), productName, request.quantity());
        log.info("Adjusted product {} in {} to {} by {}: {}", request.productId(), warehouse.getCode(),
                request.quantity(), SecurityUtils.currentUsername(), request.reason());
        return StockResponse.from(row);
    }

    /** A product already stocked here keeps its name; a new one is looked up in product-service (400 if unknown). */
    private String productName(Long warehouseId, Long productId) {
        Optional<String> knownName = ledger.knownProductName(warehouseId, productId);
        if (knownName.isPresent()) {
            return knownName.get();
        }
        return catalog.requireProductName(productId);
    }
}
