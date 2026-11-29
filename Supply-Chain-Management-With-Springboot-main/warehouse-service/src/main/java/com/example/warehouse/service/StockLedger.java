package com.example.warehouse.service;

import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.domain.WarehouseStock;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * The basic stock operations (add, remove, set) used by the stock endpoints and by transfers.
 *
 * <p>Two requests must never both pass the capacity check or both take the last units. So anything that adds
 * stock is done while the warehouse row is locked, and the stock row itself is locked (SELECT ... FOR UPDATE)
 * before it is changed. The callers use READ_COMMITTED transactions so the totals include every committed
 * change.
 */
@Component
@Slf4j
public class StockLedger {

    /** Result of an increase: the stock row and the warehouse's total afterwards. */
    public record Added(WarehouseStock stock, long usedAfter) {
    }

    private final WarehouseRepository warehouses;
    private final WarehouseStockRepository stock;
    private final WarehouseEventPublisher events;
    private final int warningPercent;

    public StockLedger(WarehouseRepository warehouses, WarehouseStockRepository stock, WarehouseEventPublisher events,
            @Value("${warehouse.capacity-warning-percent:90}") int warningPercent) {
        this.warehouses = warehouses;
        this.stock = stock;
        this.events = events;
        this.warningPercent = warningPercent;
    }

    public void requireExists(Long warehouseId) {
        if (!warehouses.existsById(warehouseId)) {
            throw notFound(warehouseId);
        }
    }

    public Warehouse getWarehouse(Long warehouseId) {
        return warehouses.findById(warehouseId).orElseThrow(() -> notFound(warehouseId));
    }

    public Warehouse lockWarehouse(Long warehouseId) {
        return warehouses.findByIdForUpdate(warehouseId).orElseThrow(() -> notFound(warehouseId));
    }

    public static ResourceNotFoundException notFound(Long warehouseId) {
        return new ResourceNotFoundException("Warehouse not found: " + warehouseId);
    }

    public static void requireActive(Warehouse warehouse) {
        if (!warehouse.isActive()) {
            throw new ConflictException("Warehouse " + warehouse.getCode() + " is inactive");
        }
    }

    public long used(Long warehouseId) {
        return stock.sumQuantity(warehouseId);
    }

    /** Name of the product as already stocked in this warehouse, if any (no entity is loaded). */
    public Optional<String> knownProductName(Long warehouseId, Long productId) {
        return stock.findProductName(warehouseId, productId);
    }

    /** Adds stock to a warehouse whose row lock the caller holds. 409 if inactive or over capacity. */
    public Added add(Warehouse locked, Long productId, String productName, int quantity, String binLocation) {
        requireActive(locked);
        long used = stock.sumQuantity(locked.getId());
        checkCapacity(locked, used, quantity);
        WarehouseStock row = stock.findForUpdate(locked.getId(), productId)
                .orElseGet(() -> new WarehouseStock(locked.getId(), productId, productName));
        row.setQuantity(Math.addExact(row.getQuantity(), quantity));
        if (binLocation != null && !binLocation.isBlank()) {
            row.setBinLocation(binLocation.trim());
        }
        if (row.getProductName() == null) {
            row.setProductName(productName);
        }
        return new Added(stock.save(row), used + quantity);
    }

    /** Removes stock (the stock row is locked). 409 if the warehouse holds less than requested. */
    public WarehouseStock remove(Long warehouseId, Long productId, int quantity) {
        Optional<WarehouseStock> row = stock.findForUpdate(warehouseId, productId);
        int available = row.isPresent() ? row.get().getQuantity() : 0;
        if (available < quantity) {
            throw new ConflictException("Insufficient stock of product " + productId + " in warehouse " + warehouseId
                    + ": available " + available + ", requested " + quantity);
        }
        WarehouseStock stockRow = row.get();
        stockRow.setQuantity(available - quantity);
        return stock.save(stockRow);
    }

    /** Sets an absolute quantity (stock count correction) in a warehouse whose row lock the caller holds. */
    public WarehouseStock setQuantity(Warehouse locked, Long productId, String productName, int target) {
        WarehouseStock row = stock.findForUpdate(locked.getId(), productId)
                .orElseGet(() -> new WarehouseStock(locked.getId(), productId, productName));
        int delta = target - row.getQuantity();
        if (delta > 0) {
            requireActive(locked);
            checkCapacity(locked, stock.sumQuantity(locked.getId()), delta);
        }
        row.setQuantity(target);
        return stock.save(row);
    }

    /** Publishes CAPACITY_WARNING when the warehouse is filled to the configured percentage or more. */
    public void warnIfNearCapacity(Warehouse warehouse, long used) {
        boolean nearCapacity = warehouse.getCapacity() > 0
                && used * 100 >= (long) warningPercent * warehouse.getCapacity();
        if (nearCapacity) {
            BigDecimal percent = utilizationPercent(used, warehouse.getCapacity());
            log.warn("Warehouse {} at {}% capacity ({}/{})", warehouse.getCode(), percent, used, warehouse.getCapacity());
            events.capacityWarning(warehouse, used, percent);
        }
    }

    public static BigDecimal utilizationPercent(long used, int capacity) {
        if (capacity <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(used).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(capacity), 2, RoundingMode.HALF_UP);
    }

    private static void checkCapacity(Warehouse warehouse, long used, long increase) {
        if (used + increase > warehouse.getCapacity()) {
            throw new ConflictException("Warehouse " + warehouse.getCode() + " capacity exceeded: " + used + "/"
                    + warehouse.getCapacity() + " used, cannot add " + increase + " (available "
                    + Math.max(0, warehouse.getCapacity() - used) + ")");
        }
    }
}
