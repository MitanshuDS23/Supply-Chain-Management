package com.example.procurement.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * Calls to inventory-service that add received goods to the stock. They are made with the
 * procurement-service's own SERVICE token, not the caller's token: the caller was already checked here
 * (PROCUREMENT or WAREHOUSE), and for example a PROCUREMENT_OFFICER may not change stock directly.
 */
@FeignClient(name = "inventory-service", url = "${clients.inventory-service.url:}",
        configuration = ServiceAuthFeignConfiguration.class)
public interface InventoryClient {

    /** Adds received goods to the stock. A request with the same {@code operationId} is applied only once. */
    @PutMapping("/inventory/restock/{productId}")
    void restock(@PathVariable("productId") Long productId, @RequestBody StockChangeRequest request);

    /**
     * Undoes ("voids") a stock operation if it was applied. If it was not applied (yet), the id is marked as
     * voided, so the original call is refused when it arrives late. Calling it twice is harmless.
     * Internal endpoint: ADMIN or SERVICE.
     */
    @PostMapping("/inventory/operations/void")
    StockOperationVoidResult voidOperation(@RequestBody VoidStockOperationRequest request);
}
