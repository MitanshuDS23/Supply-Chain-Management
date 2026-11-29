package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Internal call to inventory-service. Uses a SERVICE token: the catalog user (MANAGER /
 * PROCUREMENT_OFFICER) is authorized here, but provisioning stock records is a system operation
 * that requires INVENTORY_WRITE downstream.
 */
@FeignClient(name = "inventory-service", configuration = ServiceAuthFeignConfiguration.class)
public interface InventoryClient {

    @PostMapping("/inventory/create-from-product")
    void createInventoryFromProduct(
            @RequestParam("productId") Long productId,
            @RequestParam("productName") String productName,
            @RequestParam("initialStock") int initialStock,
            @RequestParam("reorderLevel") int reorderLevel,
            @RequestParam("maxCapacity") int maxCapacity);
}
