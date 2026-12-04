package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Creates the stock record of a new product. The endpoint is internal (SERVICE or ADMIN only), so
 * product-service sends its own SERVICE token instead of the user's.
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
