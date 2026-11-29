package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.AdjustStockRequest;
import com.example.springapp.dto.ConsumptionRequest;
import com.example.springapp.dto.CreateInventoryRequest;
import com.example.springapp.dto.InventoryResponse;
import com.example.springapp.dto.ReorderLevelRequest;
import com.example.springapp.dto.SalesRateResponse;
import com.example.springapp.dto.SalesRatesRequest;
import com.example.springapp.dto.StockChangeRequest;
import com.example.springapp.dto.VoidOperationRequest;
import com.example.springapp.dto.VoidOperationResponse;
import com.example.springapp.models.Inventory;
import com.example.springapp.models.StockTransaction;
import com.example.springapp.service.InventoryService;
import com.example.springapp.service.InventoryService.StockChange;
import com.example.springapp.service.StockTransactionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** REST endpoints for stock records (reached through the gateway as /api/inventory). */
@RestController
@RequestMapping("/inventory")
@Validated
@RequiredArgsConstructor
public class InventoryController {

    private final InventoryService inventoryService;
    private final StockTransactionService transactionService;

    /** Returns a JSON array (not a Page), because recommendation-service and the frontend expect an array. */
    @GetMapping
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Inventory> getAllInventory(@RequestParam(defaultValue = "0") int pageNo,
            @RequestParam(defaultValue = "10") int pageSize) {
        return inventoryService.getAllInventory(pageNo, pageSize);
    }

    @GetMapping("/low-stock")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Inventory> getLowStockItems() {
        return inventoryService.getLowStockItems();
    }

    @GetMapping("/{productId}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Inventory getInventory(@PathVariable Long productId) {
        return inventoryService.getInventoryByProductId(productId);
    }

    /** Staff only: ledger rows name who moved stock and why (order numbers, purchase orders). */
    @GetMapping("/{productId}/transactions")
    @PreAuthorize(Authz.STAFF)
    public Page<StockTransaction> getTransactions(@PathVariable Long productId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return transactionService.getTransactions(productId, page, size);
    }

    @GetMapping("/{productId}/sales-rate")
    @PreAuthorize(Authz.AUTHENTICATED)
    public SalesRateResponse getSalesRate(@PathVariable Long productId,
            @RequestParam(defaultValue = "30") @Min(1) @Max(3650) int days) {
        return transactionService.getSalesRate(productId, days);
    }

    /**
     * The sales-rate endpoint for many products in one call (same access rule, same calculation): one entry per
     * requested product id (each id once), at most 500 ids, {@code days} defaults to 30.
     */
    @PostMapping("/sales-rates")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<SalesRateResponse> getSalesRates(@Valid @RequestBody SalesRatesRequest request) {
        return transactionService.getSalesRates(request.productIds(), request.daysOrDefault());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse createInventory(@Valid @RequestBody CreateInventoryRequest request) {
        return new InventoryResponse("Inventory created successfully", inventoryService.createInventory(request));
    }

    /**
     * Internal: called by product-service (SERVICE token) when a product is created. The parameters are marked
     * "not required" and checked by the validation annotations instead, because those run after the access check:
     * a caller without access always gets 403, whatever it sends.
     */
    @PostMapping("/create-from-product")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(Authz.INTERNAL)
    public InventoryResponse createInventoryFromProduct(
            @RequestParam(required = false) @NotNull @Positive Long productId,
            @RequestParam(required = false) @NotBlank @Size(max = 255) String productName,
            @RequestParam(defaultValue = "0") @PositiveOrZero int initialStock,
            @RequestParam(required = false) @PositiveOrZero Integer reorderLevel,
            @RequestParam(required = false) @Positive Integer maxCapacity) {
        Inventory inventory = inventoryService.createFromProduct(productId, productName.trim(), initialStock,
                reorderLevel, maxCapacity);
        return new InventoryResponse("Inventory created successfully", inventory);
    }

    @PutMapping("/restock/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse restock(@PathVariable Long productId, @Valid @RequestBody StockChangeRequest request) {
        return response(inventoryService.restock(productId, request), request, "Stock updated successfully");
    }

    @PutMapping("/reduce/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse reduce(@PathVariable Long productId, @Valid @RequestBody StockChangeRequest request) {
        return response(inventoryService.reduceStock(productId, request), request, "Stock updated successfully");
    }

    @PutMapping("/release/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse release(@PathVariable Long productId, @Valid @RequestBody StockChangeRequest request) {
        return response(inventoryService.releaseStock(productId, request), request, "Stock released successfully");
    }

    /**
     * Internal: undoes a stock operation by its operationId (used by order-service and procurement-service).
     * Answers 200 with {@code {operationId, status:"VOIDED", applied, inventory?}}; calling it twice is harmless.
     */
    @PostMapping("/operations/void")
    @PreAuthorize(Authz.INTERNAL)
    public VoidOperationResponse voidOperation(@Valid @RequestBody VoidOperationRequest request) {
        return inventoryService.voidOperation(request.operationId(), request.productId());
    }

    @PutMapping("/adjust/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse adjust(@PathVariable Long productId, @Valid @RequestBody AdjustStockRequest request) {
        Inventory inventory = inventoryService.adjustStock(productId, request);
        return new InventoryResponse("Stock adjusted successfully. New stock: " + inventory.getCurrentStock(), inventory);
    }

    @PutMapping("/reorder-level/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse updateReorderLevel(@PathVariable Long productId,
            @Valid @RequestBody ReorderLevelRequest request) {
        Inventory inventory = inventoryService.updateReorderLevel(productId, request.reorderLevel());
        return new InventoryResponse("Reorder level updated to: " + inventory.getReorderLevel(), inventory);
    }

    @PutMapping("/consumption/{productId}")
    @PreAuthorize(Authz.INVENTORY_WRITE)
    public InventoryResponse updateConsumption(@PathVariable Long productId,
            @Valid @RequestBody ConsumptionRequest request) {
        Inventory inventory = inventoryService.updateAverageDailyConsumption(productId,
                request.averageDailyConsumption());
        return new InventoryResponse("Consumption rate updated", inventory);
    }

    /**
     * Builds the {@code {message, inventory}} answer of restock / reduce / release. When the call repeated an
     * operationId that was already applied, the message says that nothing changed.
     */
    static InventoryResponse response(StockChange change, StockChangeRequest request, String appliedMessage) {
        Inventory inventory = change.inventory();
        String message;
        if (change.replayed()) {
            message = "Stock operation " + request.operationId()
                    + " was already applied; nothing changed. Current stock: " + inventory.getCurrentStock();
        } else {
            message = appliedMessage + ". New stock: " + inventory.getCurrentStock();
        }
        return new InventoryResponse(message, inventory);
    }
}
