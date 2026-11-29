package com.example.shipment.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Calls to order-service. They are sent with shipment-service's own SERVICE token, not with the token of the
 * logged-in user: the user (a dispatcher or the assigned delivery agent) is checked here first, and the order
 * checks must not depend on what that user may see or do in order-service.
 *
 * <p>{@code clients.order-service.url} is empty by default (the address then comes from Eureka and the load
 * balancer). Set it only to point at a fixed address, for example a stub in tests.
 */
@FeignClient(name = "order-service", contextId = "shipmentOrderClient", url = "${clients.order-service.url:}",
        configuration = ServiceAuthFeignConfiguration.class)
public interface OrderClient {

    /** Reads one order. order-service answers 404 when the order does not exist. */
    @GetMapping("/orders/{id}")
    OrderDto getOrder(@PathVariable("id") Long id);

    /**
     * Asks order-service to ship the order. order-service decides while it holds the lock on the order row:
     * CONFIRMED becomes SHIPPED; SHIPPED or DELIVERED is answered with 200 and nothing changes; any other status
     * is a 409. {@code deliveryAgentId} is optional (left out when null) and becomes the order's delivery agent
     * if it has none yet. There is no request body, and the response body ({message, order}) is not needed.
     */
    @PutMapping("/orders/{id}/ship")
    void shipOrder(@PathVariable("id") Long id,
            @RequestParam(value = "deliveryAgentId", required = false) String deliveryAgentId);
}
