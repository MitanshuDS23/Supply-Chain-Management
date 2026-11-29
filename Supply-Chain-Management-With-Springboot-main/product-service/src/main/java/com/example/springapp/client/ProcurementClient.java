package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Internal call to procurement-service, made with a SERVICE token (the endpoint is internal-only). Short
 * timeouts are configured under {@code spring.cloud.openfeign.client.config.procurement-service}.
 */
@FeignClient(name = "procurement-service", configuration = ServiceAuthFeignConfiguration.class)
public interface ProcurementClient {

    /** Number of purchase orders that contain the product and are still open. */
    @GetMapping("/purchase-orders/open-count")
    OpenPurchaseOrderCount countOpenPurchaseOrders(@RequestParam("productId") Long productId);

    /** Body of {@code GET /purchase-orders/open-count}: {@code {"productId": 1, "openPurchaseOrders": 2}}. */
    record OpenPurchaseOrderCount(Long productId, Long openPurchaseOrders) {
    }
}
