package com.example.warehouse.service;

import com.example.common.security.SecurityUtils;
import com.example.common.web.ConflictException;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.dto.CreateWarehouseRequest;
import com.example.warehouse.dto.StockResponse;
import com.example.warehouse.dto.UpdateWarehouseRequest;
import com.example.warehouse.dto.UtilizationResponse;
import com.example.warehouse.dto.WarehouseCodes;
import com.example.warehouse.dto.WarehouseResponse;
import com.example.warehouse.repository.StockTransferRepository;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Business logic for warehouses: create, update, deactivate and the read queries. */
@Service
@Slf4j
@RequiredArgsConstructor
public class WarehouseService {

    private final WarehouseRepository warehouses;
    private final WarehouseStockRepository stock;
    private final StockTransferRepository transfers;
    private final StockLedger ledger;

    @Transactional
    public WarehouseResponse create(CreateWarehouseRequest request) {
        String code = WarehouseCodes.normalize(request.code());
        if (warehouses.existsByCode(code)) {
            throw new ConflictException("Warehouse code already exists: " + code);
        }
        Warehouse warehouse = new Warehouse();
        warehouse.setCode(code);
        warehouse.setName(request.name().trim());
        warehouse.setAddress(request.address());
        warehouse.setCity(request.city());
        warehouse.setCountry(request.country());
        warehouse.setCapacity(request.capacity());
        warehouse.setManagerUsername(request.managerUsername());
        warehouse.setActive(true);
        Warehouse saved = warehouses.save(warehouse);
        log.info("Warehouse {} created by {} (capacity {})", code, SecurityUtils.currentUsername(), saved.getCapacity());
        return WarehouseResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<WarehouseResponse> list(boolean activeOnly) {
        List<Warehouse> result;
        if (activeOnly) {
            result = warehouses.findByActiveTrueOrderByCodeAsc();
        } else {
            result = warehouses.findAllByOrderByCodeAsc();
        }
        return result.stream().map(WarehouseResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public WarehouseResponse get(Long id) {
        return WarehouseResponse.from(ledger.getWarehouse(id));
    }

    /** Changes only the fields that are present in the request. The warehouse row is locked while it is changed. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WarehouseResponse update(Long id, UpdateWarehouseRequest request) {
        Warehouse warehouse = ledger.lockWarehouse(id);
        if (request.code() != null) {
            changeCode(id, warehouse, request.code());
        }
        if (request.name() != null) {
            warehouse.setName(request.name().trim());
        }
        if (request.address() != null) {
            warehouse.setAddress(request.address());
        }
        if (request.city() != null) {
            warehouse.setCity(request.city());
        }
        if (request.country() != null) {
            warehouse.setCountry(request.country());
        }
        if (request.managerUsername() != null) {
            warehouse.setManagerUsername(request.managerUsername());
        }
        if (request.capacity() != null && request.capacity() != warehouse.getCapacity()) {
            changeCapacity(id, warehouse, request.capacity());
        }
        if (request.active() != null && request.active() != warehouse.isActive()) {
            if (request.active()) {
                warehouse.setActive(true);
            } else {
                deactivateLocked(warehouse);
            }
        }
        log.info("Warehouse {} updated by {}", warehouse.getCode(), SecurityUtils.currentUsername());
        return WarehouseResponse.from(warehouses.save(warehouse));
    }

    /** A code that another warehouse already uses is a 409. */
    private void changeCode(Long id, Warehouse warehouse, String requestedCode) {
        String code = WarehouseCodes.normalize(requestedCode);
        boolean codeChanged = !code.equals(warehouse.getCode());
        if (codeChanged && warehouses.existsByCodeAndIdNot(code, id)) {
            throw new ConflictException("Warehouse code already exists: " + code);
        }
        warehouse.setCode(code);
    }

    /** The capacity cannot go below what is stored in the warehouse right now (409). */
    private void changeCapacity(Long id, Warehouse warehouse, int capacity) {
        long used = ledger.used(id);
        if (capacity < used) {
            throw new ConflictException("Capacity " + capacity + " is below the " + used
                    + " units currently stored in warehouse " + warehouse.getCode());
        }
        warehouse.setCapacity(capacity);
    }

    /** DELETE = soft delete: 409 while stock is left or transfers are still open. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WarehouseResponse deactivate(Long id) {
        Warehouse warehouse = ledger.lockWarehouse(id);
        if (warehouse.isActive()) {
            deactivateLocked(warehouse);
        }
        return WarehouseResponse.from(warehouses.save(warehouse));
    }

    @Transactional(readOnly = true)
    public List<StockResponse> stock(Long id) {
        ledger.requireExists(id);
        return stock.findByWarehouseIdOrderByProductIdAsc(id).stream().map(StockResponse::from).toList();
    }

    /** How full the warehouse is: capacity, units used, units free and the percentage used. */
    @Transactional(readOnly = true)
    public UtilizationResponse utilization(Long id) {
        Warehouse warehouse = ledger.getWarehouse(id);
        long used = ledger.used(id);
        long free = Math.max(0, warehouse.getCapacity() - used);
        return new UtilizationResponse(warehouse.getId(), warehouse.getCapacity(), used, free,
                StockLedger.utilizationPercent(used, warehouse.getCapacity()));
    }

    /** Deactivates a warehouse whose row is already locked by the caller. */
    private void deactivateLocked(Warehouse warehouse) {
        long used = ledger.used(warehouse.getId());
        if (used > 0) {
            throw new ConflictException("Warehouse " + warehouse.getCode() + " still holds " + used
                    + " units of stock; move or pick it before deactivating");
        }
        if (transfers.existsForWarehouseInStatus(warehouse.getId(), TransferStatus.OPEN)) {
            throw new ConflictException("Warehouse " + warehouse.getCode()
                    + " has open (REQUESTED/IN_TRANSIT) transfers; complete or cancel them first");
        }
        warehouse.setActive(false);
        log.info("Warehouse {} deactivated by {}", warehouse.getCode(), SecurityUtils.currentUsername());
    }
}
