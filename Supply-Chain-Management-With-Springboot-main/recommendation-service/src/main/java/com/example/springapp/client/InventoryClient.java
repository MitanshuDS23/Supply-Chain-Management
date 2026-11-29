package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import com.example.springapp.dto.InventoryDTO;
import com.example.springapp.dto.SalesRateDTO;
import com.example.springapp.dto.SalesRatesRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * Read-only inventory access. Callers are authorized (STAFF) by this service first; the aggregation then
 * runs with the service's own SERVICE token so it does not depend on each staff role's downstream rights.
 */
@FeignClient(name = "inventory-service", contextId = "recommendationInventoryClient",
        configuration = ServiceAuthFeignConfiguration.class)
public interface InventoryClient {

    /** Contract: GET /inventory returns a plain array (kept for compatibility). */
    @GetMapping("/inventory")
    List<InventoryDTO> getAllInventory(@RequestParam("pageNo") int pageNo, @RequestParam("pageSize") int pageSize);

    @GetMapping("/inventory/{productId}")
    InventoryDTO getInventoryByProductId(@PathVariable("productId") Long productId);

    /** Sales rates of up to 500 products in one call (one grouped query in inventory-service). */
    @PostMapping("/inventory/sales-rates")
    List<SalesRateDTO> getSalesRates(@RequestBody SalesRatesRequest request);
}
