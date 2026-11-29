package com.example.billing.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Reads an order from order-service. Billing uses it to check an order event before acting on it, because
 * anyone who can reach Kafka could send a made-up event. The call carries billing-service's own SERVICE token.
 * {@code clients.order-service.url} is empty by default (the address comes from Eureka); set it only to
 * point at a fixed address, for example a stub in tests.
 */
@FeignClient(name = "order-service", contextId = "billingOrderClient", url = "${clients.order-service.url:}",
        configuration = ServiceAuthFeignConfiguration.class)
public interface OrderClient {

    /** 404 when order-service does not know the order (never existed, or deleted). */
    @GetMapping("/orders/{id}")
    OrderDto getOrder(@PathVariable("id") Long id);
}
