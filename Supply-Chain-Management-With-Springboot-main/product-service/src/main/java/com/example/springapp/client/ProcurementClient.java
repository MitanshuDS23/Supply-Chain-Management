package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Calls procurement-service, also with the SERVICE token (internal endpoint). Its short timeouts are set in
 * application.properties (spring.cloud.openfeign.client.config.procurement-service).
 */
@FeignClient(name = "procurement-service", configuration = ServiceAuthFeignConfiguration.class)
public interface ProcurementClient {

    @GetMapping("/purchase-orders/open-count")
    OpenPurchaseOrderCount countOpenPurchaseOrders(@RequestParam("productId") Long productId);

    /** Answer of GET /purchase-orders/open-count, for example {"productId": 1, "openPurchaseOrders": 2}. */
    record OpenPurchaseOrderCount(Long productId, Long openPurchaseOrders) {
    }
}
