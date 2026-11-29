package com.example.billing.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Reads a purchase order from procurement-service. Billing uses it to check a procurement event before acting
 * on it. The call carries billing-service's own SERVICE token.
 * {@code clients.procurement-service.url} is empty by default (the address comes from Eureka); set it only to
 * point at a fixed address, for example a stub in tests.
 */
@FeignClient(name = "procurement-service", contextId = "billingPurchaseOrderClient",
        url = "${clients.procurement-service.url:}", configuration = ServiceAuthFeignConfiguration.class)
public interface PurchaseOrderClient {

    /** 404 when procurement-service does not know the purchase order. */
    @GetMapping("/purchase-orders/{id}")
    PurchaseOrderDto getPurchaseOrder(@PathVariable("id") Long id);
}
