package com.example.warehouse.web;

import com.example.common.security.Authz;
import com.example.warehouse.dto.AdjustStockRequest;
import com.example.warehouse.dto.CreateWarehouseRequest;
import com.example.warehouse.dto.PickStockRequest;
import com.example.warehouse.dto.ReceiveStockRequest;
import com.example.warehouse.dto.StockResponse;
import com.example.warehouse.dto.UpdateWarehouseRequest;
import com.example.warehouse.dto.UtilizationResponse;
import com.example.warehouse.dto.WarehouseResponse;
import com.example.warehouse.service.StockService;
import com.example.warehouse.service.WarehouseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST endpoints for warehouses and their stock (reached through the gateway as /api/warehouses). */
@RestController
@RequestMapping("/warehouses")
@RequiredArgsConstructor
public class WarehouseController {

    private final WarehouseService warehouseService;
    private final StockService stockService;

    @PostMapping
    @PreAuthorize(Authz.MANAGEMENT)
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateWarehouseRequest request) {
        WarehouseResponse warehouse = warehouseService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(body("Warehouse " + warehouse.code() + " created", warehouse));
    }

    @GetMapping
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<WarehouseResponse> list(@RequestParam(name = "activeOnly", defaultValue = "false") boolean activeOnly) {
        return warehouseService.list(activeOnly);
    }

    @GetMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public WarehouseResponse get(@PathVariable("id") Long id) {
        return warehouseService.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(Authz.MANAGEMENT)
    public Map<String, Object> update(@PathVariable("id") Long id, @Valid @RequestBody UpdateWarehouseRequest request) {
        WarehouseResponse warehouse = warehouseService.update(id, request);
        return body("Warehouse " + warehouse.code() + " updated", warehouse);
    }

    /** Soft delete (deactivation); 409 while stock is left. */
    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.MANAGEMENT)
    public Map<String, Object> delete(@PathVariable("id") Long id) {
        WarehouseResponse warehouse = warehouseService.deactivate(id);
        return body("Warehouse " + warehouse.code() + " deactivated", warehouse);
    }

    @GetMapping("/{id}/stock")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<StockResponse> stock(@PathVariable("id") Long id) {
        return warehouseService.stock(id);
    }

    @GetMapping("/{id}/utilization")
    @PreAuthorize(Authz.AUTHENTICATED)
    public UtilizationResponse utilization(@PathVariable("id") Long id) {
        return warehouseService.utilization(id);
    }

    @PostMapping("/{id}/stock/receive")
    @PreAuthorize(Authz.WAREHOUSE)
    public StockResponse receive(@PathVariable("id") Long id, @Valid @RequestBody ReceiveStockRequest request) {
        return stockService.receive(id, request);
    }

    @PostMapping("/{id}/stock/pick")
    @PreAuthorize(Authz.WAREHOUSE)
    public StockResponse pick(@PathVariable("id") Long id, @Valid @RequestBody PickStockRequest request) {
        return stockService.pick(id, request);
    }

    @PutMapping("/{id}/stock/adjust")
    @PreAuthorize(Authz.WAREHOUSE)
    public StockResponse adjust(@PathVariable("id") Long id, @Valid @RequestBody AdjustStockRequest request) {
        return stockService.adjust(id, request);
    }

    private static Map<String, Object> body(String message, WarehouseResponse warehouse) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("warehouse", warehouse);
        return body;
    }
}
