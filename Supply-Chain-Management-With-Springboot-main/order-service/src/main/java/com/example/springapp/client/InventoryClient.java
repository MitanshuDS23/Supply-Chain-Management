package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * Calls to inventory-service that reserve stock for an order and give it back. They are made with the
 * order-service's own SERVICE token, not the caller's token: a CUSTOMER may place an order but may not
 * change stock directly. Every stock change carries an operationId, so it can be undone ("voided") later by
 * that id (see StockReservationService). The response bodies of reduce/release are not needed, so they are
 * not read.
 */
@FeignClient(name = "inventory-service", contextId = "orderInventoryClient",
        configuration = ServiceAuthFeignConfiguration.class)
public interface InventoryClient {

    /** 409 when stock is insufficient, 404 when the product has no inventory record. */
    @PutMapping("/inventory/reduce/{productId}")
    void reduceStock(@PathVariable("productId") Long productId, @RequestBody StockChangeRequest request);

    /** Returns stock of a cancelled order (transaction type RETURNED, no capacity check). */
    @PutMapping("/inventory/release/{productId}")
    void releaseStock(@PathVariable("productId") Long productId, @RequestBody StockChangeRequest request);

    /**
     * Undoes the stock operation {@code operationId} if it was applied. If it was not applied (yet), the id is
     * marked as voided, so the original call is refused when it arrives late. Calling it twice is harmless:
     * the second call returns 200 with applied=false.
     */
    @PostMapping("/inventory/operations/void")
    VoidOperationResponse voidOperation(@RequestBody VoidOperationRequest request);
}
